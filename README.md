# HC Chess Bot – reads the board off the screen and plays (Android only, no PC)

Same idea as SS Bot: it watches the screen, works out the position, thinks with its own engine
and taps the moves itself. Made for duelling a friend in a custom chess app.

## Get the APK (all from your phone)
1. Make a new GitHub repository (Public or Private).
2. **Add file → Upload files** → pick `HCChessBot.zip` (don't unzip it) → **Commit**.
3. **Add file → Create new file**. Name it exactly `.github/workflows/build.yml`, paste the contents of `build.yml`, **Commit**.
4. Open the **Actions** tab and wait for the green tick (about 5 minutes).
5. Open **Releases** → tap **HCChess.apk** → install it.

## First run
1. Open HC Chess Bot → **Turn on accessibility** → HC Chess Bot → on.
   Greyed out? Tap it once, then Settings → Apps → HC Chess Bot → ⋮ → **Allow restricted settings**.
2. **Start screen capture** → Entire screen.
3. Open the chess app and start a **new game**. Drag the panel (by "✥ HC Chess") **off the board**.
4. **⚙ Calibrate**: put the blue 8×8 grid roughly over the board (drag inside to move, drag the yellow corners to resize) – it snaps exactly onto the squares by itself,
   then **Learn pieces**. It learns what every piece looks like from the starting position.
   You only need to redo this if the board moves or the piece style changes.
5. **▶ Start**. The bot plays the side at the **bottom** of the screen.

## Panel
- **Elo** 1200 / 1600 / 2000 / Max (rough strengths; Max thinks 5 s a move).
- **Style** Solid / Aggressive / Berserk – how much it values attacking your king and avoiding draws.
- **Sync: my move / Sync: theirs** – rebuilds the game from the screen if it ever loses track (take-backs etc.).
- **Tap mode** Tap (tap piece, tap square) or Drag. Switch if moves don't register.
- **New game** – resets; it also notices a fresh starting position by itself.
- The status line shows depth, evaluation (+ = good for the bot) and the line it's planning.

## How it works
- `core/BoardReader.java` – splits the board into 64 squares, takes each square's colour from its edge
  (so highlighted squares are fine), and matches pieces against the ones learned during calibration.
- `core/ChessBot.java` – keeps the game in sync: when the board changes it finds the legal move that explains it
  (handles castling, en passant and promotion), thinks on its turn and hands back the move to tap.
- `core/Search.java` – alpha-beta search with transposition table, quiescence, null-move, late-move reductions.
- `core/Eval.java` – tapered evaluation with king-attack, pawn-storm and mobility terms; `aggro` scales the bot's attack.
- `core/Position.java` – board, legal moves, make/unmake (verified with standard perft tests).
- `BotAccessibilityService.kt` – floating panel, calibration grid, and the taps.
- `CaptureService.kt` – screen capture at 720 px wide, ~6 reads a second.

The `tests/` folder has the desktop tests (perft, tactics, and a full simulated game read from rendered screenshots).
They're not part of the APK build.
