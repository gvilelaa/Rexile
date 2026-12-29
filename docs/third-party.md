# Third-party software

Rexile's own code is under [Apache-2.0](../LICENSE). What it includes keeps its own terms.

## Libraries

| What | License |
| --- | --- |
| [libghostty-vt](https://github.com/ghostty-org/ghostty) | MIT |
| [Tailscale](https://github.com/tailscale/tailscale) (`tsnet`) | BSD-3-Clause |
| [JSch](https://github.com/mwiede/jsch) | BSD-3-Clause |
| [Bouncy Castle](https://www.bouncycastle.org) | MIT |
| [OkHttp and Okio](https://github.com/square/okhttp) | Apache-2.0 |
| [ZXing](https://github.com/zxing/zxing) | Apache-2.0 |
| [AndroidX and Jetpack Compose](https://developer.android.com/jetpack) | Apache-2.0 |
| [Kotlin, coroutines and serialization](https://kotlinlang.org) | Apache-2.0 |

`gradle/libs.versions.toml` and `tsbridge/go.mod` have the versions.

## Fonts and icons

| What | License |
| --- | --- |
| [Inter](../app/src/main/assets/fonts/LICENSE-Inter.txt), [JetBrains Mono](../app/src/main/assets/fonts/LICENSE-JetBrainsMono.txt), [Geist Mono](../app/src/main/assets/fonts/LICENSE-GeistMono.txt), [Iosevka Term](../app/src/main/assets/fonts/LICENSE-IosevkaTerm.txt) | SIL OFL 1.1 |
| [Nerd Fonts symbols](../app/src/main/assets/fonts/LICENSE-NerdFontsSymbolsOnly.txt) | MIT |
| [Lucide](../app/src/main/assets/fonts/LICENSE-Lucide.txt) | ISC |
| [Simple Icons](../app/src/main/assets/licenses/simple-icons-CC0.md) | CC0 1.0. The marks belong to their owners. |

## Themes

The collection is [iTerm2-Color-Schemes](https://github.com/mbadolato/iTerm2-Color-Schemes), in the form that Ghostty
ships it, under the [MIT license](../app/src/main/assets/licenses/iterm2-color-schemes-MIT.txt). To update it, run
`scripts/themes.py /usr/share/ghostty/themes`.

## Program icons

Rexile matches programs and agents to bundled icons, including program icons from Superlogical.

> [!IMPORTANT]
> These tiles and the logos on them belong to their respective owners, and Rexile's license doesn't cover them. Read the
> [artwork credits](../app/src/main/assets/licenses/program-icons.txt) and check their terms before you redistribute a
> build.

To render the WebP tiles again, run `node scripts/render-program-icons.mjs /path/to/superlogical` with `rsvg-convert` and
ImageMagick installed.

## Rex

Rex is a product of Superlogical, which didn't make Rexile and doesn't endorse it. Rexile is written against Rex's
[public documentation](https://www.superlogical.com/rex/docs) and the API guide that every server publishes at
`/llms.txt`. Rex's [license](https://superlogical.com/terms) restricts using Rex to develop competing products
(section 2.2). Read it before you share builds of this app.
