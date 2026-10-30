package com.minhtos.remindrx

import android.app.Application
import android.content.Context
import com.minhtos.remindrx.alarm.AlarmController
import com.minhtos.remindrx.alarm.DoseNotifier
import com.minhtos.remindrx.data.AnchorsStore
import com.minhtos.remindrx.data.AppDatabase
import com.minhtos.remindrx.data.MedicationService
import com.minhtos.remindrx.domain.DrugDatabase
import com.minhtos.remindrx.domain.DrugMatcher

/** Hand-wired dependencies (single module, no DI framework). */
class Graph(context: Context) {
    val db = AppDatabase.create(context)
    val anchors = AnchorsStore(context)
    val notifier = DoseNotifier(context)
    val alarms = AlarmController(context, db, anchors)
    val service = MedicationService(db, alarms, notifier)

    /** Built on first use (parses the bundled drug list, about 1 MB); call from a background dispatcher. */
    val drugMatcher: DrugMatcher by lazy {
        DrugMatcher(DrugDatabase.parse(context.applicationContext.assets.open("drugs.json").bufferedReader().use { it.readText() }))
    }
}

class RemindRxApp : Application() {
    val graph by lazy { Graph(this) }
}
