# LingoForge AI

[![Build APK](https://github.com/lovisaverb/lingoforge-ai/actions/workflows/build.yml/badge.svg)](https://github.com/lovisaverb/lingoforge-ai/actions/workflows/build.yml)

An Android English coach for Mandarin-speaking learners. You chat in English with story characters and everyday roleplay partners, and every line you send gets a gentle, specific correction. Mistakes turn into spaced-repetition flashcards, and there is a timed speaking-exam simulator for TOEFL, IELTS and TOEIC.

The app's interface is in Traditional Chinese, and the English being taught is modern, natural English.

<p>
  <img src="docs/screenshots/1-grammar-correction.png" width="200" alt="Grammar correction under a chat message">
  <img src="docs/screenshots/2-register-reminder.png" width="200" alt="A 'too formal' reminder with a modern alternative">
  <img src="docs/screenshots/3-session-report.png" width="200" alt="Session report card">
</p>
<p>
  <img src="docs/screenshots/4-flashcards.png" width="200" alt="Mistake flashcards with free practice">
  <img src="docs/screenshots/5-persona-editor.png" width="200" alt="Persona editor with voice settings">
  <img src="docs/screenshots/6-exam-mode.png" width="200" alt="Exam simulator setup">
</p>

## What it does

**Roleplay with feedback on every line**
- Built-in scenes, such as tea with a hobbit, ordering at a café, or a tech job interview. You can also describe a character and let the AI create it.
- Each line you send gets a status:
  - 🟢 natural;
  - 🟡 could sound more natural;
  - 🔴 grammar or word choice;
  - 🟣 fine for the character.
- Tap a status to open the details: the corrected sentence, why it was wrong, and other ways to say it.
- Old-fashioned or overly formal phrasing gets a separate "too formal" reminder with a modern alternative. These lines still count as natural, and they don't become flashcards.
- Each scene has missions to complete, and a session report at the end.
- A "stuck" helper suggests how to say what you mean. Leave it blank and it suggests what to say next, steering you toward the missions you haven't finished.
- Display modes: corrections can expand automatically, or stay collapsed so the conversation flows.

**Mistake flashcards (SM-2)**
- Real mistakes become cards automatically, and the original wrong sentence is hidden on the front.
- Cards are grouped by issue type, and there is a free-practice mode that doesn't affect the review schedule.
- Delete a card with one tap, with undo.

**Speaking exam simulator**
- Exam formats for TOEFL iBT (2026 format), IELTS (three parts) and TOEIC Speaking, with strict prep and answer timers.
- Your answers are recorded and you can play them back.
- Scoring reports what can be judged from text, with evidence for each item. It gives an unofficial band estimate only when there is enough evidence.

**Voices**
- On-device text-to-speech is free and works by default.
- ElevenLabs or Fish Audio voices can be assigned per character. Voices are matched to each character's gender and age.
- Speaking speed is adjustable.

## Bring your own key

The app has no backend. You paste your own API key, and requests go straight from the phone to the provider.

- Chat and grading: Google Gemini, OpenAI, Anthropic Claude, xAI Grok, Kimi (Moonshot) and DeepSeek.
- With Grok, the fast `grok-4.20` non-reasoning model is picked by default; in our tests a reply with its grading came back in about 2–3 seconds.
- A "test connection" button finds which models your key can use and only lists models that answer.
- Keys are encrypted with Android Keystore (AES-256-GCM).
- Each provider can only reach its own pinned HTTPS origin, and cross-site redirects are blocked.
- System cloud backup is off. Backups are manual JSON export and import.

## Engineering notes

- Kotlin 2.4, Jetpack Compose (Material 3), minSdk 28, targetSdk 36.
- Structured LLM output for roleplay grading:
  - Gemini, OpenAI and xAI Grok use strict JSON schemas with enums.
  - Claude uses a tool schema.
  - Other providers use JSON mode with validation and repair.
  - Prompts are versioned.
- Grading failures are explained in plain language, for example an expired key, quota used up, or the provider being overloaded. You can retry a failed grade.
- 67 JVM unit tests and 24 instrumented UI tests. Every build runs the unit tests in GitHub Actions.

## How it's built

Built by one person with AI coding agents:
- Each change starts as a short written plan with acceptance criteria.
- An agent implements it with tests.
- The result is reviewed and tested with real API keys before it ships.

This repository is the public mirror of the private development repo. It updates automatically when the app changes.

## Try it

- **APK:** download `LingoForge-AI.apk` from [Releases → latest](https://github.com/lovisaverb/lingoforge-ai/releases/latest) (Android 9+). GitHub Actions builds it from this repo, and it is signed with a throwaway key, so uninstall the old build before installing a new one.
- **Build from source:** JDK 17, with Android SDK platform 37 and build-tools 37.0.0 installed.

  ```bash
  ./gradlew testDebugUnitTest assembleRelease
  ```

You need at least one API key from a supported provider to chat. On-device voices work without a key.

## License

All rights reserved. You are welcome to read the code and try the app. Please ask before reusing it.
