package com.minhtos.remindrx.data

import android.content.Context
import com.minhtos.remindrx.domain.Anchors

/** The five daily anchor times, stored as minutes after midnight. */
class AnchorsStore(context: Context) {
    private val prefs = context.getSharedPreferences("anchors", Context.MODE_PRIVATE)

    fun get(): Anchors {
        val d = Anchors()
        return Anchors(
            wake = prefs.getInt("wake", d.wake),
            breakfast = prefs.getInt("breakfast", d.breakfast),
            lunch = prefs.getInt("lunch", d.lunch),
            dinner = prefs.getInt("dinner", d.dinner),
            bedtime = prefs.getInt("bedtime", d.bedtime),
        )
    }

    fun set(a: Anchors) {
        prefs.edit()
            .putInt("wake", a.wake).putInt("breakfast", a.breakfast).putInt("lunch", a.lunch)
            .putInt("dinner", a.dinner).putInt("bedtime", a.bedtime)
            .apply()
    }
}
