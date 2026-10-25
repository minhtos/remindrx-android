package com.minhtos.remindrx.data

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.TypeConverters
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

/** A medication with its current request and optional dispense. */
data class MedicationBundle(
    val medication: MedicationEntity,
    val request: MedicationRequestEntity,
    val dispense: MedicationDispenseEntity?,
)

@Dao
interface MedicationDao {
    @Insert suspend fun insertMedication(m: MedicationEntity): Long
    @Update suspend fun updateMedication(m: MedicationEntity)
    @Insert suspend fun insertRequest(r: MedicationRequestEntity): Long
    @Update suspend fun updateRequest(r: MedicationRequestEntity)
    @Insert suspend fun insertDispense(d: MedicationDispenseEntity): Long
    @Query("DELETE FROM medication_dispense WHERE medicationId = :medicationId")
    suspend fun deleteDispenses(medicationId: Long)
    @Query("DELETE FROM medication WHERE id = :id")
    suspend fun deleteMedication(id: Long)

    @Query("SELECT * FROM medication ORDER BY name COLLATE NOCASE")
    fun observeMedications(): Flow<List<MedicationEntity>>
    @Query("SELECT * FROM medication WHERE id = :id")
    suspend fun medication(id: Long): MedicationEntity?
    @Query("SELECT * FROM medication_request")
    fun observeRequests(): Flow<List<MedicationRequestEntity>>
    @Query("SELECT * FROM medication_request WHERE status = 'ACTIVE'")
    suspend fun activeRequests(): List<MedicationRequestEntity>
    @Query("SELECT * FROM medication_request WHERE id = :id")
    suspend fun request(id: Long): MedicationRequestEntity?
    @Query("SELECT * FROM medication_request WHERE medicationId = :medicationId")
    suspend fun requestsFor(medicationId: Long): List<MedicationRequestEntity>
    @Query("SELECT * FROM medication_dispense WHERE medicationId = :medicationId LIMIT 1")
    suspend fun dispenseFor(medicationId: Long): MedicationDispenseEntity?
}

@Dao
interface DoseEventDao {
    @Insert suspend fun insert(e: DoseEventEntity): Long
    @Query("SELECT * FROM dose_event WHERE scheduledAtMillis >= :fromMillis AND scheduledAtMillis < :toMillis")
    fun observeBetween(fromMillis: Long, toMillis: Long): Flow<List<DoseEventEntity>>
    @Query("SELECT * FROM dose_event WHERE requestId = :requestId AND scheduledAtMillis = :scheduledAtMillis")
    suspend fun forDose(requestId: Long, scheduledAtMillis: Long): List<DoseEventEntity>
}

@Dao
interface AlarmDao {
    @Insert(onConflict = androidx.room.OnConflictStrategy.IGNORE)
    suspend fun insert(a: ScheduledAlarmEntity): Long
    @Query("SELECT * FROM scheduled_alarm WHERE requestId = :requestId")
    suspend fun forRequest(requestId: Long): List<ScheduledAlarmEntity>
    @Query("SELECT * FROM scheduled_alarm")
    suspend fun all(): List<ScheduledAlarmEntity>
    @Query("DELETE FROM scheduled_alarm WHERE requestId = :requestId")
    suspend fun deleteForRequest(requestId: Long)
    @Query("DELETE FROM scheduled_alarm WHERE requestId = :requestId AND doseAtMillis = :doseAt AND triggerAtMillis = :triggerAt")
    suspend fun delete(requestId: Long, doseAt: Long, triggerAt: Long)
    @Query("DELETE FROM scheduled_alarm")
    suspend fun deleteAll()
}

@Database(
    entities = [
        MedicationEntity::class,
        MedicationRequestEntity::class,
        MedicationDispenseEntity::class,
        DoseEventEntity::class,
        ScheduledAlarmEntity::class,
    ],
    version = 1,
    exportSchema = true,
)
@TypeConverters(Converters::class)
abstract class AppDatabase : RoomDatabase() {
    abstract fun medications(): MedicationDao
    abstract fun doseEvents(): DoseEventDao
    abstract fun alarms(): AlarmDao

    companion object {
        fun create(context: Context): AppDatabase =
            Room.databaseBuilder(context.applicationContext, AppDatabase::class.java, "remindrx.db").build()
    }
}
