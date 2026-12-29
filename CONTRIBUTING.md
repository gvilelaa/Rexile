# Contributing to Rexile

Thanks for helping. Bug reports, fixes, docs and tests on devices the maintainer doesn't have are all useful.

By taking part you agree to the [code of conduct](CODE_OF_CONDUCT.md). Security problems go through the
[security policy](SECURITY.md), not through issues.

## Before you write code

- **A small fix** can go straight to a pull request.
- **A feature or a change in behavior** starts with an [issue](https://github.com/gvilelaa/Rexile/issues/new/choose), so
  nobody builds something that won't be merged.
- **Rex's apps are off limits as a source.** Rexile is written against Rex's public documentation and the API guide that
  every server publishes. Don't contribute anything taken from unpacking or decompiling Rex's software.

## Set up

1. Follow [Building](docs/building.md) to install the tools and build the native libraries once.
2. Read [Architecture](docs/architecture.md) for where things live, and [Design](docs/design.md) before you change a screen.
3. Run the unit tests: `./gradlew :app:testDebugUnitTest`.

The debug build installs next to the release as `dev.rexile.debug`, so it never touches your own hosts and settings.

## Make a change

- Branch from `main`, and keep one concern per pull request.
- Add a test that fails without your change where that's possible. [Testing](docs/testing.md) says which kind fits.
- If someone using the app would notice, add a line under `[Unreleased]` in [CHANGELOG.md](CHANGELOG.md).
- Update the docs in the same pull request.

### Code style

- Kotlin follows the [official conventions](https://kotlinlang.org/docs/coding-conventions.html). `.editorconfig` has the
  indentation. C++ uses two spaces, and Go uses `gofmt`.
- Comments say why, not what.
- Shell scripts pass `shellcheck --severity=warning`.
- Think twice about a new dependency. It adds to the APK, the start-up time and what has to be trusted.

### Words in the app

The app talks to people who run agents on their own computer. Keep its texts short, plain and concrete. An error says
what happened and what to do next. Use typographic apostrophes (’) in the interface.

### Commits

[Conventional Commits](https://www.conventionalcommits.org), in the imperative, with the area in parentheses:

```
fix(ssh): keep the session when a jump host drops
```

| Type | For | Raises |
| --- | --- | --- |
| `feat` | Something new to use | Minor |
| `fix`, `perf` | Something that works better | Patch |
| `refactor`, `docs`, `test`, `build`, `ci`, `style`, `chore` | Nothing that someone using the app would notice | Patch |

A `!` after the type marks a breaking change. The body says why, when the title doesn't.

## Open a pull request

Fill in the template. CI has to pass: it runs the unit tests, Android lint, the Go tests and `shellcheck`, and builds the
app. The connected tests need a Rex server, so CI can't run them. Say in the pull request which ones you ran.

Show anything visible with screenshots in light and dark mode, taken with a throwaway server.

## License

Contributions are licensed under [Apache-2.0](LICENSE), like the rest of the project. Only add third-party code, fonts or
artwork whose license allows it, and list it in [Third-party software](docs/third-party.md).
