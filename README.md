# SS Bot – Sideswipe 1v1 bot (Android only, no PC)

## Get the APK (all from your phone)
1. Make a GitHub account, then tap **+ → New repository** (name it anything, Public or Private).
2. In the repo: **Add file → Upload files** → pick `SideswipeBot.zip` (don't unzip it) → **Commit**.
3. **Add file → Create new file**. Name it exactly `.github/workflows/build.yml`, paste the contents of `build.yml`, **Commit**.
4. Open the **Actions** tab and wait for the green tick (about 5 minutes).
5. Open **Releases** (repo front page, or `/releases`) → tap **SSBot.apk** → install it.
   Your browser may ask for "Install unknown apps" permission – allow it.

To change something later: edit the code (or upload a new zip) and commit. A new release builds by itself and installs over the old app.

## First run
1. Open SS Bot → **Turn on accessibility** → SS Bot → on.
   Greyed out? Tap it once, then Settings → Apps → SS Bot → ⋮ → **Allow restricted settings**.
2. **Start screen capture** → Entire screen.
3. Open Sideswipe. Drag the panel by "✥ SS Bot" away from the game buttons.
4. Optional: **⚙ Setup → Test**. It presses jump, boost, then the stick right/left/up/down. The button positions come from your own recording, so they should already line up.
5. **▶ Start**. **👁 Debug** shows what the bot sees.

## How it sees (v2)
- A small neural network (`assets/net.bin`, run by `Net.kt` in plain Kotlin) finds the ball and the cars. It was trained on your short-stack recording.
- Your car is the one with the green boost ring or kickoff arrow above it. After that it's tracked by team colour. **Car: Auto** works this out; you can also force Blue or Orange.
- The camera moves, so the brain works in on-screen positions: floor height comes from where the cars usually sit, and distances are measured in screen heights.

## Panel
- **Map** Short / Large (large is untuned for now).
- **Style** Calm / Normal / Aggro.
- The status line shows what it's doing, the fps, and which team it thinks you are.

## Oppo / ColorOS
Battery → SS Bot → allow background activity. Allow auto-launch. Lock SS Bot in Recents.
If it stops pressing buttons, turn its accessibility switch off and on again.

## Code
- `Vision.kt` – colour blob finder (ball = white, cars = blue/orange). Colour ranges are in `Core.kt`.
- `Brain.kt` – the hard-coded logic. `PROFILES` holds the short stack vs large settings.
- `TouchEngine.kt` – holds stick + jump + boost at the same time with accessibility gestures.
- `CaptureService.kt` – screen capture at 480 px wide, about 30 fps.
- `BotAccessibilityService.kt` – floating panel, setup screen and debug overlay.
