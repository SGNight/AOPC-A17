# 31 — AOPC Help

`aopc-help` is the in-image user guide: a system app that opens on a table of
contents and renders Markdown articles stored as APK assets. It is separate
from this wiki: `docs/` holds engineering notes and measurements, while the app
carries the user-facing explanation of AOPC, the desktop, the Game Manager,
games, hardware, root, the terminal, logs and troubleshooting.

The app is static. It has no permissions, reads no properties or files at
runtime, makes no network requests, and does not execute the commands it
prints.

## Source layout

| Path | Contents |
|---|---|
| `aopc-help/app/Android.bp` | `AopcHelp` `android_app`; Compose and Material 3 from tree prebuilts |
| `aopc-help/app/src/main/java/com/aopc/help/` | `MainActivity`, `HelpApp`, `HelpCatalog`, `HelpContent`, `Markdown`, `ArticleScreen`, `ArticleFooter`, `HelpScreens`, `HelpTheme` |
| `aopc-help/app/src/main/assets/help/` | 30 Markdown articles, named `<id>.md` |
| `aopc-help/app/src/main/res/` | strings, theme, adaptive launcher icon (`menu_book` vector) |
| `aopc-help/app/tests/MarkdownTest.kt` | reader tests on the host JVM |
| `aopc-help/aopc-help.mk` | product package declaration (`AopcHelp`) |
| `aopc-help/LICENSE` | AOPC-NC-SA 1.0 |

The root-level source tree is staged into
`android_17/vendor/aopc/aopchelp/` by `tools/stage-aopchelp.sh`, and
`device.mk` inherits `aopc-help.mk`. The app is platform-signed but not
privileged and needs no privapp allowlist entry.

## Content and navigation

`HelpCatalog.kt` defines 14 ordered sections containing 30 articles. Each
article has an id matching its asset filename, a title and a summary. The
articles cover:

- Getting started and first boot
- Desktop, windows, widgets and a second monitor
- Keyboard, mouse and the mouse model
- App installation, storage and files
- Game Manager, key mapping, profiles/backups and identity profiles
- Running games and ARM compatibility
- Display, graphics, brightness and hardware support
- Root, updates, Termux and terminal commands
- Logs, crashes and troubleshooting
- Technical appendix

An article page shows its title, parsed blocks and a footer with previous and
next articles in catalog order (absent at the ends). Opening next pushes onto
the back stack rather than replacing it. Search matches article titles,
summaries and body text over the index built by `HelpContent`; snippets start
on a line boundary, strip leading Markdown markers and render through the same
inline parser as the article.

## Markdown reader

`Markdown.kt` is a small self-contained parser, with no Android imports, so the
same code runs in the app and in host tests. It supports:

| Syntax | Output |
|---|---|
| `## `, `### ` | headings |
| blank-line separated text | paragraphs |
| `- ` | bullet list |
| `1. ` | numbered list |
| fenced code blocks | horizontally scrollable monospace block |
| `> ` | note block |
| `**bold**`, `*italic*`, `` `code` `` | inline runs |

Wrapped continuation lines of a list item are joined into the same item.
Unsupported Markdown is treated as text rather than throwing. Articles are
assets, not resources, so the catalog references ids that are stable names
rather than generated resource ids.

## UI

Material 3 Expressive components from the tree's prebuilts: top app bar with
search field, adaptive lazy grid of section cards, list rows inside sections,
suggestion chips, reading progress indicator and jump-to-top button. Colours
come from the platform role colours and follow light/dark; the type scale is
one step larger than Material's default for reading on a desktop monitor.

## Build and verification

```sh
./tools/stage-aopchelp.sh           # stage into the AOSP tree
./tools/typecheck-java.sh           # compile Kotlin/resources against platform jar
./tools/test-help-markdown.sh       # host JVM reader tests
./tools/build-aopchelp-apk.sh       # app-only APK -> out/aopc-help/AopcHelp.apk
./build.sh android                  # shipping image build
```

`stage-aopchelp.sh` checks that the module and articles are present in the
staged tree and refuses to overwrite local edits without `--force`.
`build-aopchelp-apk.sh` signs with the platform key and verifies that every
article is present in the APK before success; it is an iteration path, not a
replacement for the image build. `./tools/precheck.sh` reports staging drift.

## Limits

- The guide is a snapshot baked into the image; it does not reflect later
  configuration or state changes until a new image is built.
- The reader supports only the Markdown subset above; adding another construct
  requires updating both the parser and its tests.
- The app requests no permissions and has no dynamic content, so it cannot
  display live logs, device properties or downloaded updates.
