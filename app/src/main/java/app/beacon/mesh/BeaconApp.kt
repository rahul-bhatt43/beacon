package app.beacon.mesh

import android.Manifest
import android.app.Notification
import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.RingtoneManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.core.app.NotificationCompat
import androidx.core.app.Person
import androidx.core.content.ContextCompat
import app.beacon.mesh.data.ChatMessage
import app.beacon.mesh.data.Contact
import app.beacon.mesh.data.DirectMessage
import app.beacon.mesh.net.Alert
import app.beacon.mesh.ui.headline
import app.beacon.mesh.voice.Call
import app.beacon.mesh.voice.VoicePlayer

class BeaconApp : Application() {
    lateinit var mesh: Mesh
        private set

    @Volatile
    private var visible = false
    private val unread = ArrayList<ChatMessage>()

    override fun onCreate() {
        super.onCreate()
        val notifications = getSystemService(NotificationManager::class.java)
        notifications.createNotificationChannel(
            NotificationChannel(CHANNEL_MESSAGES, "Messages", NotificationManager.IMPORTANCE_HIGH)
        )
        notifications.createNotificationChannel(
            NotificationChannel(CHANNEL_SERVICE, "Staying reachable", NotificationManager.IMPORTANCE_LOW)
        )
        notifications.createNotificationChannel(
            NotificationChannel(CHANNEL_SOS, "SOS from people nearby", NotificationManager.IMPORTANCE_HIGH).apply {
                enableVibration(true)
                vibrationPattern = longArrayOf(0, 500, 200, 500, 200, 500)
            }
        )
        mesh = Mesh(this)
        mesh.onAlertChanged = ::notifyAlert
        mesh.onIncoming = ::notifyMessage
        mesh.onIncomingDirect = ::notifyDirect
        notifications.createNotificationChannel(
            NotificationChannel(CHANNEL_CALLS, "Calls", NotificationManager.IMPORTANCE_HIGH).apply {
                setSound(
                    RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE),
                    AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_NOTIFICATION_RINGTONE).build(),
                )
                enableVibration(true)
                vibrationPattern = longArrayOf(0, 900, 900)
                lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            }
        )
        val main = Handler(Looper.getMainLooper())
        mesh.onCall = { call -> main.post { showCall(call) } }
        mesh.onMissed = { call -> main.post { notifyMissed(call) } }
        mesh.start()
    }

    fun setVisible(value: Boolean) {
        visible = value
        if (!value) return
        synchronized(unread) { unread.clear() }
        getSystemService(NotificationManager::class.java).cancel(MESSAGE_NOTIFICATION)
    }

    private fun mayNotify() = Build.VERSION.SDK_INT < 33 || ContextCompat.checkSelfPermission(
        this, Manifest.permission.POST_NOTIFICATIONS
    ) == PackageManager.PERMISSION_GRANTED

    /** Shown even while the app is open: an SOS should buzz wherever you are. */
    private fun notifyAlert(alert: Alert) {
        if (!mayNotify()) return
        val notification = NotificationCompat.Builder(this, if (alert.urgent) CHANNEL_SOS else CHANNEL_MESSAGES)
            .setSmallIcon(R.drawable.ic_notification)
            .setColor(getColor(R.color.beacon_accent))
            .setContentTitle(alert.headline())
            .setContentText(alert.note.ifEmpty { if (alert.urgent) "Tap to see where they are" else null })
            .setCategory(if (alert.urgent) NotificationCompat.CATEGORY_ALARM else NotificationCompat.CATEGORY_STATUS)
            .setContentIntent(openApp(this, sos = true))
            // Its own group, or Android may fold it in with the routine "Beacon is on" notice.
            .setGroup("sos-${alert.sender}")
            .setAutoCancel(true)
            .build()
        // One slot per person, so "safe" replaces their SOS.
        getSystemService(NotificationManager::class.java).notify("sos-${alert.sender}", 3, notification)
    }

    /** Rings for an incoming call, over the lock screen if needed, and stops as soon as it changes. */
    private fun showCall(call: Call?) {
        val notifications = getSystemService(NotificationManager::class.java)
        MeshService.refresh()
        if (call == null || !call.incoming || call.phase != Call.Phase.RINGING) return notifications.cancel(CALL_NOTIFICATION)
        VoicePlayer.stop()
        if (!mayNotify()) return
        val decline = PendingIntent.getService(
            this, 5, Intent(this, MeshService::class.java).setAction(MeshService.ACTION_DECLINE), PendingIntent.FLAG_IMMUTABLE,
        )
        val open = openApp(this, action = "call")
        val notification = NotificationCompat.Builder(this, CHANNEL_CALLS)
            .setSmallIcon(R.drawable.ic_notification)
            .setColor(getColor(R.color.beacon_accent))
            .setContentText("Beacon call")
            .setCategory(NotificationCompat.CATEGORY_CALL)
            .setStyle(
                NotificationCompat.CallStyle.forIncomingCall(
                    Person.Builder().setName(call.name).setImportant(true).build(), decline, openApp(this, action = ANSWER),
                )
            )
            .setContentIntent(open)
            .setFullScreenIntent(open, true)
            .setOngoing(true)
            .setGroup("call")
            .build()
        notification.flags = notification.flags or Notification.FLAG_INSISTENT // Keep ringing.
        notifications.notify(CALL_NOTIFICATION, notification)
    }

    private fun notifyMissed(call: Call) {
        if (!mayNotify()) return
        val notification = NotificationCompat.Builder(this, CHANNEL_MESSAGES)
            .setSmallIcon(R.drawable.ic_notification)
            .setColor(getColor(R.color.beacon_accent))
            .setContentTitle("Missed call from ${call.name}")
            .setCategory(NotificationCompat.CATEGORY_MISSED_CALL)
            .setContentIntent(openApp(this, chat = call.peerId))
            .setAutoCancel(true)
            .setGroup("missed-${call.peerId}")
            .build()
        getSystemService(NotificationManager::class.java).notify("missed-${call.peerId}", 6, notification)
    }

    private fun notifyDirect(contact: Contact, message: DirectMessage) {
        if (!mayNotify()) return
        val builder = NotificationCompat.Builder(this, CHANNEL_MESSAGES)
            .setSmallIcon(R.drawable.ic_notification)
            .setColor(getColor(R.color.beacon_accent))
            .setContentTitle("New private message")
        // Lock screens set to hide sensitive content show only the title.
        val hidden = builder.build()
        val notification = builder
            .setContentTitle(contact.name)
            .setContentText(message.text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(message.text))
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setPublicVersion(hidden)
            .setContentIntent(openApp(this, chat = contact.id))
            .setAutoCancel(true)
            .setGroup("direct-${contact.id}")
            .build()
        getSystemService(NotificationManager::class.java).notify(directTag(contact.id), 4, notification)
    }

    fun clearDirectNotification(peerId: Long) =
        getSystemService(NotificationManager::class.java).cancel(directTag(peerId), 4)

    private fun directTag(peerId: Long) = "direct-$peerId"

    private fun notifyMessage(message: ChatMessage) {
        if (visible || !mayNotify()) return
        val style = NotificationCompat.MessagingStyle(Person.Builder().setName("You").build())
            .setConversationTitle("Everyone nearby")
            .setGroupConversation(true)
        synchronized(unread) {
            unread += message
            if (unread.size > 8) unread.removeAt(0)
            unread.forEach {
                val from = Person.Builder().setName(it.name).setKey(it.sender.toString()).build()
                style.addMessage(it.text, it.time, from)
            }
        }
        val notification = NotificationCompat.Builder(this, CHANNEL_MESSAGES)
            .setSmallIcon(R.drawable.ic_notification)
            .setColor(getColor(R.color.beacon_accent))
            .setStyle(style)
            .setContentIntent(openApp(this))
            .setAutoCancel(true)
            .build()
        getSystemService(NotificationManager::class.java).notify(MESSAGE_NOTIFICATION, notification)
    }

    companion object {
        const val CHANNEL_MESSAGES = "messages"
        const val CHANNEL_SERVICE = "service"
        const val CHANNEL_SOS = "sos"
        const val CHANNEL_CALLS = "calls"
        const val ANSWER = "answer"
        private const val CALL_NOTIFICATION = 5
        const val EXTRA_SOS = "sos"
        const val EXTRA_CHAT = "chat"
        private const val MESSAGE_NOTIFICATION = 2

        fun openApp(
            context: Context, sos: Boolean = false, chat: Long? = null, action: String? = null,
        ): PendingIntent = PendingIntent.getActivity(
            context, chat?.hashCode() ?: if (sos) 1 else 0,
            Intent(context, MainActivity::class.java).putExtra(EXTRA_SOS, sos)
                // The action keeps each person's notification separate; extras alone don't.
                .apply { if (chat != null) setAction("chat-$chat").putExtra(EXTRA_CHAT, chat) }
                .apply { if (action != null) setAction(action) },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
    }
}

val Context.mesh: Mesh get() = (applicationContext as BeaconApp).mesh
