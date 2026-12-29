# Design

How Rexile looks, moves and speaks, for whoever changes a screen.

## What comes first

1. **The question.** An agent that waits is the reason to pick up the phone. It's the most visible thing on every
   screen, in the program’s own words. Show choices when Rex can confirm the request. A question detected on
   screen leads to the live terminal for review.
2. **The terminal.** Everything around it takes its colors from the terminal's theme and gives it as much room as it can.
3. **The thumb.** What's used often is within reach at the foot of the screen. What's used rarely can be at the top.

Color means something: yellow waits for you, blue works or is chosen, green is done, red failed or can't be undone. A
screen where nothing happens has almost no color.

## Parts

Use these before drawing something new. They have their states, sizes, haptics and semantics.

| For | Use | In |
| --- | --- | --- |
| A page | `Page`, `PageTitle`, `Group`, `SettingRow` and the other rows | `Components.kt` |
| Something over the page | `RexSheet` for doing, `RexDialog` for one question, `Menu` for choosing | `Parts.kt`, `Components.kt` |
| Typing | `RexField`, `SearchField` | `Parts.kt` |
| Buttons | `BigButton` (one solid one for each screen), `RoundButton`, `IconTap`, `ActionTile`, `Chip` | `Components.kt` |
| What a program does | `StatusMark`, and `QuestionAbout` with `AnswerButtons` for what it asks | `Parts.kt`, `Answers.kt` |
| Waiting | `Skeleton` for content, `Spinner` for an action, `ProgressLine` for a known length | `Parts.kt` |
| Nothing there | `EmptyState`, with what to do about it | `Parts.kt` |
| Icons | `Glyphs`, from Lucide. One stroke, 24 by 24 | `Glyphs.kt` |
| Colors, type | `rx` and `MaterialTheme.typography`, and `LocalMono` for code | `Theme.kt` |

A raw Material dialog, sheet, text field, slider or progress bar doesn't belong in a screen.

## Motion

`Motion.kt` says how things move. In short: they answer a finger at once, settle on a spring, and come from where they
were asked for. Only layers and drawings move, never the layout, and nothing moves without end except what's working.
`animated()` turns all of it off with Android's **Remove animations** and in Battery Saver, so every state has to make
sense without it. The app observes the animation scale while visible. Opening and closing the tablet sidebar
changes the remote terminal size once. Move the visual layers separately to avoid repeated line reflow.

## Touch

Targets are at least 44 dp, or 48 dp where a mistake matters. `LocalFeel` gives each kind of moment its own haptic: a
key, a step, on, off, lift, drop, a yes and a no. One gesture has one of them.

## Answering from afar

`Question.read` finds a menu on a program's screen, and only if it's clearly one. `Answers.give` reads the screen again
right before the key goes out and refuses if the question changed. Nothing else may send an answer to a terminal that
isn't on screen.

## Wide screens

From 840 dp there are two panes. Pages keep a readable width, sheets stay 620 dp wide, and nothing important is far from
the edges that the hands hold. Use the available window and the user’s text scale when choosing how many
columns fit. A short phone in landscape can show an approval and its choices side by side. A narrow phone
stacks them. Keep both actions clear of the floating controls and leave enough scroll space for the last row
when the keyboard opens.

## States

Each screen has: loading, empty, offline, error, one item, many items, very long names, light and dark, large text, and
a program's own background behind it. Look at all of them before calling it done.
