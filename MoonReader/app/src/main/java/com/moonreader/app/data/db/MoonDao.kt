package com.moonreader.app.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

@Dao
abstract class MoonDao {
    // ---- works
    @Query("SELECT * FROM works WHERE id = :id") abstract suspend fun work(id: Long): WorkEntity?
    @Query("SELECT * FROM works WHERE id = :id") abstract fun workFlow(id: Long): Flow<WorkEntity?>
    @Upsert abstract suspend fun upsertWork(w: WorkEntity)
    @Upsert abstract suspend fun upsertWorks(w: List<WorkEntity>)
    @Query("SELECT * FROM works") abstract suspend fun allWorks(): List<WorkEntity>
    @Query("UPDATE works SET downloaded = :d WHERE id = :id") abstract suspend fun setDownloaded(id: Long, d: Boolean)
    @Query("UPDATE works SET readerOpened = 1 WHERE id = :id") abstract suspend fun setReaderOpened(id: Long)
    @Query("UPDATE works SET lastChapterIndex = :idx WHERE id = :id") abstract suspend fun setLastChapter(id: Long, idx: Int)
    @Query("UPDATE works SET subscribed = :s WHERE id = :id") abstract suspend fun setSubscribed(id: Long, s: Boolean)
    @Query("UPDATE works SET subscribed = 0 WHERE subscribed = 1 AND id NOT IN (:ids)") abstract suspend fun unsubscribeExcept(ids: List<Long>)
    @Query("SELECT * FROM works WHERE subscribed = 1 ORDER BY updatedEpoch DESC, title") abstract fun subscribedWorks(): Flow<List<WorkEntity>>
    @Query("SELECT id FROM works WHERE subscribed = 1") abstract suspend fun subscribedIds(): List<Long>

    @Query(
        """SELECT w.id AS workId, w.downloaded AS downloaded, w.readerOpened AS readerOpened,
           (SELECT COUNT(*) FROM chapters c WHERE c.workId = w.id AND c.read = 1) AS readCount,
           (SELECT COUNT(*) FROM chapters c2 WHERE c2.workId = w.id) AS chapterCount
           FROM works w"""
    )
    abstract fun localStates(): Flow<List<WorkLocalState>>

    // ---- chapters
    @Query("SELECT * FROM chapters WHERE workId = :workId ORDER BY position") abstract fun chaptersFlow(workId: Long): Flow<List<ChapterEntity>>
    @Query("SELECT * FROM chapters WHERE workId = :workId ORDER BY position") abstract suspend fun chapters(workId: Long): List<ChapterEntity>
    @Query("SELECT * FROM chapters") abstract suspend fun allChapters(): List<ChapterEntity>
    @Upsert abstract suspend fun upsertChapters(list: List<ChapterEntity>)
    @Query("DELETE FROM chapters WHERE workId = :workId AND id NOT IN (:keep)") abstract suspend fun deleteChaptersExcept(workId: Long, keep: List<Long>)
    @Query("UPDATE chapters SET read = :read WHERE id = :id") abstract suspend fun setChapterRead(id: Long, read: Boolean)
    @Query("UPDATE chapters SET read = :read WHERE workId = :workId") abstract suspend fun setAllRead(workId: Long, read: Boolean)
    @Query("UPDATE chapters SET scrollItem = :item, scrollOffset = :offset WHERE id = :id") abstract suspend fun setScroll(id: Long, item: Int, offset: Int)
    @Query("UPDATE chapters SET downloaded = :d WHERE id = :id") abstract suspend fun setChapterDownloaded(id: Long, d: Boolean)

    // ---- to-read list
    @Insert(onConflict = OnConflictStrategy.IGNORE) abstract suspend fun addToRead(e: ToReadEntity)
    @Upsert abstract suspend fun upsertToRead(list: List<ToReadEntity>)
    @Query("DELETE FROM to_read WHERE workId = :id") abstract suspend fun removeToRead(id: Long)
    @Query("SELECT EXISTS(SELECT 1 FROM to_read WHERE workId = :id)") abstract fun inToRead(id: Long): Flow<Boolean>
    @Query("SELECT w.* FROM to_read t JOIN works w ON w.id = t.workId ORDER BY t.addedAt DESC") abstract fun toReadWorks(): Flow<List<WorkEntity>>
    @Query("SELECT * FROM to_read") abstract suspend fun allToRead(): List<ToReadEntity>

    // ---- queue
    @Query("SELECT w.* FROM queue q JOIN works w ON w.id = q.workId ORDER BY q.position") abstract fun queueWorks(): Flow<List<WorkEntity>>
    @Query("SELECT * FROM queue ORDER BY position") abstract suspend fun queue(): List<QueueEntity>
    @Query("SELECT COUNT(*) FROM queue") abstract suspend fun queueCount(): Int
    @Query("SELECT COALESCE(MAX(position), 0) FROM queue") abstract suspend fun queueMaxPos(): Int
    @Insert(onConflict = OnConflictStrategy.IGNORE) abstract suspend fun addQueue(e: QueueEntity)
    @Query("DELETE FROM queue WHERE workId = :id") abstract suspend fun removeQueue(id: Long)
    @Query("SELECT EXISTS(SELECT 1 FROM queue WHERE workId = :id)") abstract fun inQueue(id: Long): Flow<Boolean>
    @Upsert abstract suspend fun upsertQueue(list: List<QueueEntity>)
    @Query("DELETE FROM queue") abstract suspend fun clearQueue()

    @Transaction
    open suspend fun reorderQueue(ids: List<Long>) {
        clearQueue()
        upsertQueue(ids.mapIndexed { i, id -> QueueEntity(id, i + 1) })
    }

    // ---- local history
    @Upsert abstract suspend fun upsertHistory(e: LocalHistoryEntity)
    @Upsert abstract suspend fun upsertHistory(list: List<LocalHistoryEntity>)
    @Query("DELETE FROM local_history WHERE workId NOT IN (SELECT workId FROM local_history ORDER BY openedAt DESC LIMIT 100)")
    abstract suspend fun trimHistory()
    @Query("SELECT w.* FROM local_history h JOIN works w ON w.id = h.workId ORDER BY h.openedAt DESC") abstract fun historyWorks(): Flow<List<WorkEntity>>
    @Query("SELECT * FROM local_history") abstract suspend fun allHistory(): List<LocalHistoryEntity>

    // ---- saved searches
    @Query("SELECT * FROM saved_searches ORDER BY name COLLATE NOCASE") abstract fun savedSearches(): Flow<List<SavedSearchEntity>>
    @Query("SELECT * FROM saved_searches") abstract suspend fun allSavedSearches(): List<SavedSearchEntity>
    @Upsert abstract suspend fun upsertSavedSearch(e: SavedSearchEntity)
    @Upsert abstract suspend fun upsertSavedSearches(list: List<SavedSearchEntity>)
    @Query("DELETE FROM saved_searches WHERE id = :id") abstract suspend fun deleteSavedSearch(id: Long)

    // ---- blocked tags
    @Query("SELECT tag FROM blocked_tags ORDER BY tag COLLATE NOCASE") abstract fun blockedTagsFlow(): Flow<List<String>>
    @Query("SELECT tag FROM blocked_tags") abstract suspend fun blockedTags(): List<String>
    @Insert(onConflict = OnConflictStrategy.IGNORE) abstract suspend fun addBlocked(e: BlockedTagEntity)
    @Query("DELETE FROM blocked_tags WHERE tag = :tag") abstract suspend fun removeBlocked(tag: String)
}
