# AAMT Schedule (Android) - one app per edition

| Edition | Package | What you get |
|---|---|---|
| PUBLIC | `com.aamt.schedule` | Schedule + built-in Notes (per subject) + alarms + widget + update notifications |
| ADMIN  | `com.aamt.schedule.admin` | Exactly the same app, plus a gold Admin button. No extra icons. |

Both have a single launcher icon. After a green build in the Actions tab download
`AAMT-Schedule-PUBLIC-APK` (students) or `AAMT-Schedule-ADMIN-APK` (admins only).

## Notes
Open the Notes button (or tap a class on the widget) -> pick a subject -> notes for that subject.
Notes autosave to a private file, so they survive closing the app and app updates.
Share a note with ⤴ (any chat app). Classmates can use *Share -> AAMT Schedule* to drop it into
the matching subject, or copy it and use menu -> "Paste a shared note".

## Widget
- Refresh button: refresh now. The small line under the date shows "Updated <time>" or why a sync failed.
- Refreshes itself about every 15 minutes (even with the app closed) and whenever the app opens.
- Tap a class card -> notes for that subject. Calendar marks no-class and cancelled days.

## Notifications
When a refresh finds a new assignment, event, exam, no-class day or cancelled class you get one notification.
Android 13+ asks for permission the first time the app opens.


## Automatic assignment updates (v4.2)
- The open app checks Firebase every 5 minutes and refreshes the website view when a new assignment ID appears.
- A chained inexact AlarmManager refresh requests a check every 5 minutes while the app is closed; Android may defer it in Doze or battery saver.
- WorkManager remains as a 15-minute-or-longer background fallback (Android platform minimum).
- Successful background refreshes run the existing new-item notification check and redraw the home-screen widget.
- Truly immediate updates require Firebase Cloud Messaging triggered by a Firestore write; periodic polling cannot guarantee delivery while the app is closed.


## Instant assignment notifications
See [FCM-SETUP.md](FCM-SETUP.md). Real-time push requires adding the Firebase Android app config and deploying the included Firestore-triggered Cloud Function. Five-minute polling remains as a fallback.

## Alarm sound default
Alarms now default to vibration only. The alarm settings screen also offers a Vibration only option; system tones and custom audio remain available.

## Notes checklists and sharing
Tap the checkbox marker at the start of a checklist line to toggle it. Notes can be shared through Android's share sheet; classmates with AAMT Schedule installed can choose the app to import the note into the matching subject.
