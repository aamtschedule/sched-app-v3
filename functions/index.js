const { onDocumentWritten } = require("firebase-functions/v2/firestore");
const { initializeApp } = require("firebase-admin/app");
const { getMessaging } = require("firebase-admin/messaging");
const { getFirestore } = require("firebase-admin/firestore");

initializeApp();

function isAssignment(data) {
  return !!data && data.type === "assignment";
}

function assignmentChanged(before, after) {
  if (!isAssignment(after)) return false;
  if (!isAssignment(before)) return true;
  const fields = ["name", "title", "description", "deadline", "subjectId", "link"];
  return fields.some((key) => (before[key] ?? "") !== (after[key] ?? ""));
}

exports.notifyNewAssignment = onDocumentWritten(
  { document: "events/{eventId}", region: "us-central1" },
  async (event) => {
    const before = event.data.before.exists ? event.data.before.data() : null;
    const after = event.data.after.exists ? event.data.after.data() : null;
    if (!assignmentChanged(before, after)) return;

    const name = String(after.name || after.title || "New assignment");
    const subject = String(after.subjectId || "");
    const deadline = String(after.deadline || "");
    const description = String(after.description || "");
    const body = [subject, description || (deadline ? `Due ${deadline}` : "A new assignment was posted")]
      .filter(Boolean).join(" · ").slice(0, 180);

    await getMessaging().send({
      topic: "aamt_assignments",
      data: {
        type: "new_assignment",
        eventId: event.params.eventId,
        title: name.slice(0, 100),
        body,
      },
      android: { priority: "high", ttl: 24 * 60 * 60 * 1000 },
    });
  }
);
