package com.minhtos.remindrx

import android.app.Application
import android.content.Context
import com.minhtos.remindrx.alarm.AlarmController
import com.minhtos.remindrx.alarm.DoseNotifier
import com.minhtos.remindrx.data.AnchorsStore
import com.minhtos.remindrx.data.AppDatabase
import com.minhtos.remindrx.data.MedicationService

/** Hand-wired dependencies (single module, no DI framework). */
class Graph(context: Context) {
    val db = AppDatabase.create(context)
    val anchors = AnchorsStore(context)
    val notifier = DoseNotifier(context)
    val alarms = AlarmController(context, db, anchors)
    val service = MedicationService(db, alarms, notifier)
}

class RemindRxApp : Application() {
    val graph by lazy { Graph(this) }
}
