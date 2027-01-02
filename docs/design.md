# Design

## Screen priorities

1. **Pending questions.** Keep the program’s wording visible. Offer answers only when Rexile can
   confirm the request. Send inferred questions to the live terminal for review.
2. **Terminal space.** Use the terminal theme for surrounding controls and preserve room for output.
3. **Reach.** Place frequent actions near the bottom of the screen.

Pair status colors with a label or symbol. Yellow indicates a pending request, blue indicates work or
selection, green indicates completion and red indicates failure or a destructive action.

## Search and selection

- Keep the search field outside the result list’s scroll fade. Display results in keyboard navigation
  order with the best match first. In short windows, leave space for the keyboard and a selectable hit.
- Preserve the selected entry by its key when a live update reorders results. Resolve the current
  selection on Enter even if the previous arrow event has yet to draw a frame.
- Apply a theme on tap or Enter. Keep comparison separate so browsing never changes the saved theme.
- Check both flows in [OnboardingTest](../app/src/androidTest/java/dev/rexile/OnboardingTest.kt)
  and repeat the [layout checks](testing.md#layout-checks) with large text.

## Parts

These shared components provide consistent sizing, interaction states, haptics and accessibility semantics.

| For | Use | In |
| --- | --- | --- |
| A page | `Page`, `PageTitle`, `Group`, `SettingRow` and the other rows | `Components.kt`, `Rows.kt` |
| Something over the page | `RexSheet` for doing, `RexDialog` for one question, `Menu` for choosing | `Parts.kt`, `Components.kt` |
| Typing | `RexField`, `SearchField` | `Parts.kt` |
| Buttons | `BigButton` (one solid one for each screen), `RoundButton`, `IconTap`, `ActionTile`, `Chip` | `Components.kt` |
| What a program does | `StatusMark`, and `QuestionAbout` with `AnswerButtons` for what it asks | `Parts.kt`, `Answers.kt` |
| Waiting | `Skeleton` for content, `Spinner` for an action, `ProgressLine` for a known length | `Parts.kt` |
| Nothing there | `EmptyState`, with what to do about it | `Parts.kt` |
| Icons | `Glyphs`, from Lucide. One stroke, 24 by 24 | `Glyphs.kt` |
| Colors, type | `rx` and `MaterialTheme.typography`, and `LocalMono` for code | `Theme.kt` |

Use the shared wrappers for Material dialogs, sheets, text fields, sliders and progress bars.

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

Check loading, empty, offline and error states. Test one item, long lists and long names with
large text in both light and dark mode. Check contrast over a program’s own background.
