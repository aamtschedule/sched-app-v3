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
