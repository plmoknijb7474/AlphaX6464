# AlphaX6464

--- LOCAL PROJECT README ---

# Survey Agent Android — Phase 1

Starter Android Studio project using Kotlin + Jetpack Compose.

## Included
- Main Android app screen.
- Add/remove multiple custom API provider configurations.
- Local AES-GCM encryption backed by Android Keystore.
- Floating overlay permission flow and a basic overlay button.
- No automatic browser clicking, form submission, CAPTCHA solving, or fabricated answers.

## Build
1. Open this folder in Android Studio (Hedgehog or newer).
2. Install Android SDK 35 and JDK 17.
3. Let Gradle sync.
4. Run the `app` configuration on an Android 8.0+ device.
5. Tap **تفعيل الزر العائم** and grant the overlay permission.

## API format
This phase stores:
- Provider name
- HTTPS Base URL
- Model ID
- API key

It does not send requests yet. Phase 2 will add a tested provider adapter (OpenAI-compatible chat-completions first) and connection testing.

## Important implementation notes
- API keys are encrypted locally with AES/GCM and an Android Keystore key.
- Keep `allowBackup=false`; review backup and device migration behavior before release.
- The Chrome overlay is a user-invoked helper surface only. Chrome's private DOM is not exposed to this app.
- For accessibility, add a clearly disclosed, user-enabled AccessibilityService only for permitted assistive functions. Do not use it to bypass site protections or automate deceptive survey completion.


## Phase 1.1 — Chrome observer + human-verification alert
- Adds an opt-in AccessibilityService scoped to Chrome.
- Watches accessible page text for common human-verification prompts.
- Posts a high-priority notification asking the user to complete the check.
- Does not solve CAPTCHA, click verification widgets, or bypass site protections.

### Enable
1. Install and open the app.
2. In Android Settings, open Accessibility > Installed/Downloaded apps.
3. Enable **Survey Agent Screen Observer** only if you want Chrome page monitoring.
4. Allow notifications for Survey Agent on Android 13+.
5. Open Chrome and test on a page that visibly exposes accessible verification text.

Detection is heuristic: some CAPTCHA widgets expose no readable accessibility text, so no detector can guarantee detection on every site. Accessibility access is powerful; enable it only for this app and disable it when not in use.


## Phase 1.3 — Multi-provider AI Brain + local answer memory
- OpenAI-compatible Chat Completions adapter with sequential provider fallback.
- Reads accessible Chrome page text through the opt-in accessibility service.
- Extracts a likely current question and retrieves similar user-confirmed Q/A memory.
- Model returns structured JSON: answer, confidence, needsUser, reason.
- When grounded in local confirmed memory with confidence >= 0.85, the answer becomes available for insertion into the focused Chrome field.
- If the model lacks reliable personal information, it refuses to guess and asks the user.
- Memory is encrypted locally with Android Keystore.
- API requests send page text and relevant memory to the selected external API provider. Do not include sensitive information unless you trust that provider.
- The model does not submit forms, advance surveys automatically, or solve/bypass CAPTCHA.

- Main app includes a form to add user-confirmed Q/A facts to encrypted local memory.
- Only entries explicitly marked `user_confirmed` are retrieved for model grounding; model outputs are never silently promoted into confirmed memory.


## Phase 1.4 — guarded provider failover and confirmed-memory actions

- Keeps ordered automatic fallback across configured OpenAI-compatible providers when a provider call fails or returns an invalid response.
- Uses conservative Chrome question extraction: the app proceeds only when it finds exactly one clear question candidate.
- Adds a local safety gate that stops on detected CAPTCHA/human verification, ambiguous questions, and unknown personal questions.
- Separates `user_confirmed` memory from `ai_generated` suggestions. Only confirmed entries are eligible for retrieval; generated suggestions require an explicit user confirmation in the app.
- Automatically inserts an answer only when the model output exactly matches a retrieved, user-confirmed memory answer.
- Automatically clicks only an exact visible option label matching that same confirmed answer. It blocks submit/finish/next/continue controls.
- Re-checks for human verification immediately before browser insertion/clicking.
- No CAPTCHA solving, no survey submission, and no fabricated personal answers.

### Important limitations
Chrome Accessibility exposes only the text and controls made available by the page. Some sites hide question text or CAPTCHA state from accessibility; detection is heuristic and cannot guarantee recognition of every page. Review all permissions and provider data-sharing practices. The app sends page text and relevant confirmed memory to the configured API provider.


## Phase 1.5 — Gemini defaults + active provider switching
- New provider form is prefilled with Google Gemini OpenAI-compatible Base URL and `gemini-3.8-flash`; API key remains blank and must be entered by the user.
- Multiple providers can be saved and managed in the app.
- Each provider has an Activate control; the active provider is tried first, with the existing fallback order retained for other configured providers.
- The active provider ID is stored locally; API keys remain encrypted with Android Keystore.


## Phase 1.6 — Gemini 3.5 Flash-Lite and API test
- Default model: `gemini-3.5-flash-lite` using Google's OpenAI-compatible Chat Completions endpoint.
- Adds a connection test that sends a short test prompt only; it does not send page text or saved memory.
- Uses low reasoning effort and JSON response mode for structured answer requests.
- API keys must be entered by the user and remain encrypted in local app storage. Never commit API keys to Git.
- Includes a custom adaptive launcher icon.
