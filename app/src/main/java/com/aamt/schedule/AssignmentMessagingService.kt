package com.aamt.schedule

import com.google.firebase.messaging.FirebaseMessaging
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage

/** Receives server-pushed assignment events; no polling delay is involved. */
class AssignmentMessagingService : FirebaseMessagingService() {
    override fun onNewToken(token: String) {
        super.onNewToken(token)
        subscribeToAssignmentTopic()
    }

    override fun onMessageReceived(message: RemoteMessage) {
        super.onMessageReceived(message)
        if (message.data["type"] != "new_assignment") return
        val title = message.data["title"] ?: "New assignment"
        val body = message.data["body"] ?: "A new assignment was posted."
        Notifier.postPush(applicationContext, title, body)
        Thread {
            try { SyncWorker.runNow(applicationContext, checkNotifications = false) } catch (_: Exception) { }
            try {
                sendBroadcast(android.content.Intent(MainActivity.ACTION_ASSIGNMENTS_UPDATED)
                    .setPackage(packageName))
            } catch (_: Exception) { }
        }.start()
    }

    companion object {
        fun subscribeToAssignmentTopic() {
            try {
                FirebaseMessaging.getInstance().subscribeToTopic("aamt_assignments")
            } catch (_: Exception) { }
        }
    }
}
