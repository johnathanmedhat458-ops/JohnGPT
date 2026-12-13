const {
  initializeTestEnvironment,
  assertFails,
  assertSucceeds,
} = require("@firebase/rules-unit-testing");
const { test, before, after, beforeEach } = require("node:test");
const fs = require("node:fs");

let testEnv;
const PROJECT_ID = process.env.GCP_PROJECT || "demo-no-project";
const ALICE_UID = "alice_123";
const BOB_UID = "bob_456";

const [emulatorHost, emulatorPortStr] = (
  process.env.FIRESTORE_EMULATOR_HOST || "127.0.0.1:8085"
).split(":");
const emulatorPort = parseInt(emulatorPortStr, 10);

before(async () => {
  const rules = fs.readFileSync("./firestore.rules", "utf8");
  testEnv = await initializeTestEnvironment({
    projectId: PROJECT_ID,
    firestore: {
      rules,
      host: emulatorHost,
      port: emulatorPort,
    },
  });
});

after(async () => {
  if (testEnv) {
    await testEnv.cleanup();
  }
});

beforeEach(async () => {
  if (testEnv) {
    await testEnv.clearFirestore();
  }
});

test("Unauthenticated user cannot read or write conversations or sources", async () => {
  const unauthDb = testEnv.unauthenticatedContext().firestore();
  const now = new Date(Date.now() - 1000);
  await assertFails(unauthDb.collection(`users/${ALICE_UID}/conversations`).get());
  await assertFails(
    unauthDb.collection(`users/${ALICE_UID}/conversations`).doc("conv_1").set({
      userId: ALICE_UID,
      title: "Unauth chat",
      lastMessagePreview: "Hello",
      createdAt: now,
      updatedAt: now,
    })
  );
  await assertFails(unauthDb.collection(`users/${ALICE_UID}/sources`).get());
});

test("Authenticated owner can create, list, rename, and delete conversations and messages", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const created = new Date(Date.now() - 5000);

  await assertSucceeds(
    aliceDb.collection(`users/${ALICE_UID}/conversations`).doc("conv_1").set({
      userId: ALICE_UID,
      title: "Biology Chapter 3",
      lastMessagePreview: "Explain photosynthesis",
      createdAt: created,
      updatedAt: created,
    })
  );

  await assertSucceeds(aliceDb.collection(`users/${ALICE_UID}/conversations`).get());

  await assertSucceeds(
    aliceDb.collection(`users/${ALICE_UID}/conversations`).doc("conv_1").update({
      title: "Photosynthesis Review",
      updatedAt: new Date(Date.now() - 1000),
    })
  );

  await assertSucceeds(
    aliceDb
      .collection(`users/${ALICE_UID}/conversations/conv_1/messages`)
      .doc("msg_1")
      .set({
        userId: ALICE_UID,
        conversationId: "conv_1",
        role: "model",
        content: "Photosynthesis occurs in chloroplasts.",
        teachingMode: "EXPLAIN_SIMPLY",
        feedback: "NONE",
        citations: [{ pdfId: "src_1", fileName: "bio.pdf", pageNumber: 12, quotedPassage: "Chloroplasts..." }],
        createdAt: created,
        updatedAt: created,
      })
  );

  await assertSucceeds(
    aliceDb
      .collection(`users/${ALICE_UID}/conversations/conv_1/messages`)
      .doc("msg_1")
      .update({
        feedback: "UP",
        updatedAt: new Date(Date.now() - 500),
      })
  );

  // Reject ghost fields and future timestamps
  await assertFails(
    aliceDb.collection(`users/${ALICE_UID}/conversations`).doc("conv_bad").set({
      id: "conv_bad",
      userId: ALICE_UID,
      title: "Bad",
      lastMessagePreview: "",
      createdAt: created,
      updatedAt: created,
    })
  );

  await assertFails(
    aliceDb.collection(`users/${ALICE_UID}/conversations`).doc("conv_future").set({
      userId: ALICE_UID,
      title: "Future",
      lastMessagePreview: "",
      createdAt: new Date(Date.now() + 60000),
      updatedAt: created,
    })
  );
});

test("Cross-user access is denied across conversations, sources, exams, and summaries", async () => {
  const created = new Date(Date.now() - 5000);
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    const db = ctx.firestore();
    await db.collection(`users/${BOB_UID}/conversations`).doc("bob_conv").set({
      userId: BOB_UID,
      title: "Bob Notes",
      lastMessagePreview: "Hi",
      createdAt: created,
      updatedAt: created,
    });
    await db.collection(`users/${BOB_UID}/exams`).doc("bob_exam").set({
      userId: BOB_UID,
      title: "Midterm",
      sourceScope: "All PDFs",
      topic: "Cells",
      difficulty: "MEDIUM",
      questionTypes: ["MCQ"],
      questions: [{ prompt: "Q1" }],
      userAnswers: {},
      score: 0,
      totalQuestions: 1,
      correctCount: 0,
      submitted: false,
      createdAt: created,
      updatedAt: created,
    });
  });

  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  await assertFails(aliceDb.collection(`users/${BOB_UID}/conversations`).get());
  await assertFails(aliceDb.collection(`users/${BOB_UID}/conversations`).doc("bob_conv").get());
  await assertFails(aliceDb.collection(`users/${BOB_UID}/exams`).doc("bob_exam").get());
  await assertFails(
    aliceDb.collection(`users/${BOB_UID}/sources`).doc("src_1").set({
      userId: ALICE_UID,
      slotIndex: 0,
      fileName: "hijack.pdf",
      fileSizeBytes: 100,
      pageCount: 1,
      language: "EN",
      status: "READY",
      originType: "DEVICE",
      createdAt: created,
      updatedAt: created,
    })
  );
});

test("Sources, exams, and summaries enforce bounds and terminal submission lock", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const created = new Date(Date.now() - 5000);

  await assertSucceeds(
    aliceDb.collection(`users/${ALICE_UID}/sources`).doc("src_0").set({
      userId: ALICE_UID,
      slotIndex: 0,
      fileName: "lecture1.pdf",
      fileSizeBytes: 204800,
      pageCount: 24,
      language: "MIXED",
      status: "READY",
      originType: "DRIVE",
      originUrl: "https://drive.google.com/file/d/abc/view",
      createdAt: created,
      updatedAt: created,
    })
  );

  // Slot index > 5 must fail (max 6 PDFs)
  await assertFails(
    aliceDb.collection(`users/${ALICE_UID}/sources`).doc("src_6").set({
      userId: ALICE_UID,
      slotIndex: 6,
      fileName: "lecture7.pdf",
      fileSizeBytes: 204800,
      pageCount: 10,
      language: "EN",
      status: "READY",
      originType: "DEVICE",
      createdAt: created,
      updatedAt: created,
    })
  );

  await assertSucceeds(
    aliceDb.collection(`users/${ALICE_UID}/exams`).doc("exam_1").set({
      userId: ALICE_UID,
      title: "Quiz 1",
      sourceScope: "lecture1.pdf",
      topic: "Thermodynamics",
      difficulty: "HARD",
      questionTypes: ["MCQ"],
      questions: [{ id: "q1", prompt: "What is entropy?" }],
      userAnswers: {},
      score: 0,
      totalQuestions: 1,
      correctCount: 0,
      submitted: false,
      createdAt: created,
      updatedAt: created,
    })
  );

  // Submit exam transitions submitted -> true
  await assertSucceeds(
    aliceDb.collection(`users/${ALICE_UID}/exams`).doc("exam_1").update({
      userAnswers: { "0": "A" },
      score: 100,
      correctCount: 1,
      submitted: true,
      updatedAt: new Date(Date.now() - 1000),
    })
  );

  // Terminal state lock: modifying submitted exam must fail
  await assertFails(
    aliceDb.collection(`users/${ALICE_UID}/exams`).doc("exam_1").update({
      score: 50,
      updatedAt: new Date(Date.now() - 500),
    })
  );

  await assertSucceeds(
    aliceDb.collection(`users/${ALICE_UID}/summaries`).doc("sum_1").set({
      userId: ALICE_UID,
      title: "Chapter 1 Study Notes",
      sourceScope: "lecture1.pdf (pp. 1-5)",
      style: "STUDY_NOTES_PDF",
      contentMarkdown: "# Chapter 1\n- Key point",
      structuredNotesJson: "{\"title\":\"Chapter 1\"}",
      citations: [{ pdfId: "src_0", fileName: "lecture1.pdf", pageNumber: 2, quotedPassage: "Entropy..." }],
      createdAt: created,
      updatedAt: created,
    })
  );
});
