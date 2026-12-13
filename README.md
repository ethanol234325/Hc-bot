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
1. Open SS Bot → **Turn on accessibility** → find SS Bot → turn it on.
   Greyed out? Settings → Apps → SS Bot → ⋮ → **Allow restricted settings**, then try again.
2. **Start screen capture** → choose Entire screen.
3. Open Sideswipe. The floating panel shows up. Drag it by "✥ SS Bot" to a spot with no game buttons.
4. In a match tap **⚙ Setup**:
   - Drag STICK, JUMP, BOOST onto the game's buttons (Stick −/+ sets how far the bot pushes the stick).
   - Drag the green box corners onto the edges of the field.
   - Tap **Learn ball** while the ball is on screen.
   - Do it again on the other map (**Field: Short/Large**).
   - **Test** presses jump, boost, then the stick right/left/up/down. Check they land.
   - **✓ Done** saves.
5. Set **Car** to your bot's colour, then tap **▶ Start**. **👁 Debug** shows what it sees.

## Panel
- **Map** Auto / Short / Large – Auto picks by ball size.
- **Style** Calm / Normal / Aggro – how much it challenges and how high it goes for aerials.
- The status line shows the map, what it's doing (kickoff, attack, shadow, retreat, aerial, flip) and the fps.

## Oppo / ColorOS
Battery → SS Bot → allow background activity. Allow auto-launch. Lock SS Bot in Recents.
If it stops pressing buttons, turn its accessibility switch off and on again.

## Code
- `Vision.kt` – colour blob finder (ball = white, cars = blue/orange). Colour ranges are in `Core.kt`.
- `Brain.kt` – the hard-coded logic. `PROFILES` holds the short stack vs large settings.
- `TouchEngine.kt` – holds stick + jump + boost at the same time with accessibility gestures.
- `CaptureService.kt` – screen capture at 480 px wide, about 30 fps.
- `BotAccessibilityService.kt` – floating panel, setup screen and debug overlay.
