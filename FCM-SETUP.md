# Instant assignment notifications (FCM)

The Android client now subscribes to the `aamt_assignments` Firebase Cloud Messaging topic. The Cloud Function sends a high-priority data message whenever an `events/{eventId}` Firestore document is created as an assignment or an existing assignment's relevant details change. The Android app posts the notification and refreshes its saved schedule/widget after receiving it.

## One-time Firebase setup (required for actual instant delivery)

1. Open Firebase Console for project **schedule-3f07b**.
2. In Project settings -> Your apps, register two Android apps:
   - Public package: `com.aamt.schedule`. Put its `google-services.json` at `app/src/public/google-services.json`.
   - Admin package: `com.aamt.schedule.admin`. Put its `google-services.json` at `app/src/admin/google-services.json`.
   The Google Services Gradle plugin is enabled automatically when both files are present.
3. Build and install the updated PUBLIC and ADMIN APKs. Open each app once with internet so it can obtain an FCM token and subscribe to `aamt_assignments`.
4. Install Firebase CLI, sign in, and select project `schedule-3f07b`:
   ```sh
   npm install -g firebase-tools
   firebase login
   firebase use schedule-3f07b
   ```
5. Deploy the Cloud Function from the project root:
   ```sh
   cd functions
   npm install
   cd ..
   firebase deploy --only functions:notifyNewAssignment
   ```
6. Test by creating a new Firestore document in `events` with `type: "assignment"`. A notification should arrive without waiting for the five-minute refresh cycle. Editing an assignment's title/name, description, deadline, subjectId, or link also triggers an update.

## Important

- Instant push delivery requires internet access on the phone and an enabled Firebase Cloud Messaging service. It cannot deliver while the phone has no internet; the app will still show cached data and sync later.
- A five-minute polling refresh remains as a fallback. FCM push is the immediate path when the Cloud Function is deployed.
- Do not put service-account credentials in the Android app. The Cloud Function uses Firebase's server-side credentials.
- If your Firebase project has billing/plan restrictions for Cloud Functions, Firebase may require enabling billing before deployment.
- The Android build includes the FCM library but deliberately does not include a fake `google-services.json`. Add the real file from your Firebase project before expecting the client to register for push.
