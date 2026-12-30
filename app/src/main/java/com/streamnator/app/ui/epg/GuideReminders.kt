package com.streamnator.app.ui.epg

import android.app.Activity
import android.app.Application
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import androidx.appcompat.app.AlertDialog
import com.streamnator.app.R
import com.streamnator.app.domain.model.EpgProgram
import java.lang.ref.WeakReference

internal data class GuideReminder(val channel: String, val title: String, val startTime: Long)

internal class GuideReminderQueue {
    private val reminders = mutableSetOf<GuideReminder>()

    fun contains(reminder: GuideReminder) = reminder in reminders

    fun toggle(reminder: GuideReminder): Boolean {
        if (reminders.remove(reminder)) return false
        reminders.add(reminder)
        return true
    }

    fun takeDue(now: Long): List<GuideReminder> {
        val due = reminders.filter { it.startTime <= now }.sortedBy { it.startTime }
        reminders.removeAll(due.toSet())
        return due
    }

    fun nextStart(): Long? = reminders.minOfOrNull { it.startTime }
}

internal object GuideReminders : Application.ActivityLifecycleCallbacks {
    private val queue = GuideReminderQueue()
    private val handler = Handler(Looper.getMainLooper())
    private var activity = WeakReference<Activity>(null)
    private val check = Runnable { deliverAndSchedule() }

    fun init(app: Application) {
        app.registerActivityLifecycleCallbacks(this)
    }

    fun contains(program: EpgProgram): Boolean = queue.contains(program.reminder())

    fun toggle(program: EpgProgram): Boolean {
        val added = queue.toggle(program.reminder())
        deliverAndSchedule()
        return added
    }

    private fun EpgProgram.reminder() = GuideReminder(channelId, title, startTime)

    private fun deliverAndSchedule() {
        handler.removeCallbacks(check)
        val current = activity.get() ?: return
        if (current.isFinishing || current.isDestroyed) return
        val now = System.currentTimeMillis()
        val due = queue.takeDue(now)
        if (due.isNotEmpty()) {
            AlertDialog.Builder(current)
                .setTitle(R.string.guide_reminder_title)
                .setMessage(due.joinToString("\n") { "${it.title} — ${it.channel}" })
                .setPositiveButton(android.R.string.ok, null)
                .show()
        }
        queue.nextStart()?.let {
            handler.postDelayed(check, (it - now).coerceIn(1L, 60_000L))
        }
    }

    override fun onActivityResumed(activity: Activity) {
        this.activity = WeakReference(activity)
        deliverAndSchedule()
    }

    override fun onActivityPaused(activity: Activity) {
        if (this.activity.get() === activity) {
            this.activity.clear()
            handler.removeCallbacks(check)
        }
    }

    override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {}
    override fun onActivityStarted(activity: Activity) {}
    override fun onActivityStopped(activity: Activity) {}
    override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}
    override fun onActivityDestroyed(activity: Activity) {}
}
