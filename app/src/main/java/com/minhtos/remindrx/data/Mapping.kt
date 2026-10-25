package com.minhtos.remindrx.data

import com.minhtos.remindrx.domain.DispenseInfo
import com.minhtos.remindrx.domain.Directions
import com.minhtos.remindrx.domain.MedicationInfo
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate

fun MedicationEntity.toInfo() = MedicationInfo(name, strength, form, rxnormCode)

fun MedicationRequestEntity.toDirections() = Directions(
    frequency = frequency,
    mealRelation = mealRelation,
    timesOfDay = timesOfDay,
    dayOfWeek = dayOfWeek?.let(DayOfWeek::of),
    boundsStart = LocalDate.ofEpochDay(boundsStartEpochDay),
    doseText = doseText,
)

fun MedicationDispenseEntity.toInfo() =
    DispenseInfo(quantityDispensed, whenHandedOverEpochDay?.let(LocalDate::ofEpochDay))

val MedicationRequestEntity.authoredOn: Instant get() = Instant.ofEpochMilli(authoredOnMillis)
