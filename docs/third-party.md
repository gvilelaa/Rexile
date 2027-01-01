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

The APK includes the license texts for [Ghostty](../app/src/main/assets/licenses/ghostty-MIT.txt),
[Tailscale](../app/src/main/assets/licenses/tailscale-BSD.txt) and [JSch](../app/src/main/assets/licenses/jsch-BSD.txt).
Read them offline in **Settings → About**. When updating these dependencies, compare the bundled
texts with the licenses at the pinned revisions.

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

The program icons come from Superlogical. The [manifest](../app/src/main/assets/licenses/superlogical-icons.json) lists the
icon names used by the renderer. The [artwork credits](../app/src/main/assets/licenses/program-icons.txt)
also cover the additional monochrome marks.

The tiles and logos belong to their respective owners. Check their terms before redistributing a build.

To render the WebP tiles again, run `node scripts/render-program-icons.mjs /path/to/superlogical` with `rsvg-convert` and
ImageMagick installed.

## Rex

Rex is a product of Superlogical. Rexile is an independent client built against the
[public documentation](https://www.superlogical.com/rex/docs) and the server’s `/llms.txt` API guide.
See the [Rex terms](https://superlogical.com/terms) for conditions on using Rex.
