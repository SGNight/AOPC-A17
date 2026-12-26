# AOPC Help

The operating system's own guide: what AOPC is, how the desktop behaves, what the games
need, and what to do when something goes wrong. It ships in the image, so it is there
from the first boot, and it asks for no permission at all.

Sources are Kotlin, and the module is `AopcHelp` in `app/Android.bp`. The screens are
Jetpack Compose with Material 3, from the tree's own prebuilts, the same modules the
desktop shell and the Games Manager are built from.

## The shape of it

| file | what it does |
|---|---|
| `MainActivity` | the front door: the activity and the theme it applies |
| `HelpApp` | the root and the navigation: the stack of where the reader has been, the back button, and the search |
| `HelpCatalog` | the table of contents: the sections, the articles, and the order the guide reads in |
| `HelpContent` | reading the articles off the main thread, and the search index |
| `Markdown` | the guide's own Markdown reader: headings, paragraphs, lists, code blocks, notes, and the bold, italic and code runs inside a line |
| `ArticleScreen` | the reader: one block of an article becomes one piece of the page |
| `ArticleFooter` | the way back and the way on at the end of an article: the previous and the next one in the guide's order |
| `HelpScreens` | the table of contents, a section, and the search |
| `HelpTheme` | the platform's role colours, light and dark |
| `app/src/main/assets/help/` | the articles themselves, one Markdown file each |
| `app/tests/MarkdownTest.kt` | the reader's tests: what a heading, a list, a code block, a note and a bold, italic or code run become |
| `app/src/main/res/drawable/menu_book_24.xml` | the app's own mark: Material's `menu_book` glyph, drawn as a vector so it is the same shape at every size |

## The articles

They are **assets**, not resources. A resource would mean aapt2 giving every file an id
and the table of contents naming ids that change when a file is renamed; an asset is a
name in a directory, and the article's file name is the same thing as its id.

One file per article, named after the article:

```text
app/src/main/assets/help/brightness.md
```

The table of contents names the file, so a new article is two changes: the file, and one
entry in `HelpCatalog.kt`.

## What the guide covers

The guide is **thirty articles** in **thirteen sections**, and it reads in the order a
person meets the system:

- **Getting started** — what AOPC is, and what the machine does when it starts.
- **The desktop** — the taskbar, the windows, the widgets and a second screen.
- **Keyboard and mouse** — how the pointer and the keys reach an app.
- **Apps and files** — what comes with the system, and where your files live.
- **The Game Manager** — the app that maps the keys, starts the games, and changes
  what the port says it is: the app itself, the layouts as files and their import
  and export, and the identity with the Device Manager.
- **Games and ARM apps** — running a game full screen, and what an ARM app needs.
- **Screen and graphics** — which drivers run, and the brightness slider.
- **Your hardware** — the WiFi, the network, the sound and the touchpad.
- **Root and updates** — KernelSU, what root gives you, and what comes next.
- **The terminal** — Termux, the commands that read the system, and the files they
  work on.
- **Logs and crashes** — how to get the logs off the port, and what a game's crash
  means.
- **When something goes wrong** — the symptoms you can see, and what to do.
- **The technical appendix** — how the port is built, and what it changes.

The commands in the guide are written for **Termux**, the terminal the port ships,
and the ones that touch the port's own files start with `su 0 sh -c '…'` — root on this
port is granted per app, the KernelSU manager is where the grant is made, and this
port's `su` takes a uid and a command, not a `-c` flag.

## The Markdown the reader understands

The reader is this tree's own, and it is small on purpose: the writer and the reader
live in the same repository, so a construct the reader does not know is a construct
nobody writes.

| construct | what it becomes |
|---|---|
| `## ` and `### ` | a section heading |
| a paragraph | body text |
| `- ` | a bullet list |
| `1. ` | a numbered list |
| ```` … ```` | a monospaced code block, scrollable sideways |
| `> ` | a note, in a box of its own |
| `**bold**`, `*italic*` and \`code\`` | a bold run, an italic run and a code run inside a line |
| a list item that runs over the margin | one item: the reader joins the wrapped line back |

Nothing else. No tables, no images, no links, no HTML.

## How it is built

The sources live at the repo root, **outside** `android_17/`, so Soong never sees them
there. `tools/stage-aopchelp.sh` copies the tree into `android_17/vendor/aopc/aopchelp/`
before the build, `aopc-help.mk` declares the product package, and `device.mk`
inherits it. The stage script refuses to overwrite a staged tree that was edited by
hand, and it fails the build if the module or the articles are missing from the staged
copy: an app that is not in the build graph builds green and ships nothing.

```sh
./tools/stage-aopchelp.sh          # stage the tree into the AOSP copy
./tools/typecheck-java.sh          # compile it against the platform jar (seconds)
./tools/test-help-markdown.sh      # run the reader's tests on the host JVM
```

The typecheck gate compiles the Kotlin against the platform jar and the tree's own
Compose prebuilts, and links the resources with aapt2. It takes seconds and catches
what a full build would catch half an hour later.

### Building the app on its own

`tools/build-aopchelp-apk.sh` builds **only this app** -- aapt2, kotlinc with the
Compose plugin, d8, zipalign and apksigner -- and writes
`out-aopchelp/AopcHelp.apk` with the platform key. It asserts that every article is
inside the APK before it signs it, and it prints the sha256 of the result.

```sh
./tools/build-aopchelp-apk.sh      # -> out-aopchelp/AopcHelp.apk and its sha256
adb install -r out-aopchelp/AopcHelp.apk
```

This is the **iteration** path, not the shipping path. A full `m AopcHelp` rebuilds
the tree around the module and takes far longer than the change; the shipping path is
`./build.sh android`, which builds the module as part of the image. The script exists
so a change to the reader or a screen can be measured on the port in minutes, the
way `tools/build-keymapper-apk.sh` does for the Games Manager.

## The look of it

The screens are **Material 3 Expressive**, on the tree's own prebuilts
(material3 1.5.0-alpha16): a `TopAppBar`, an adaptive `LazyVerticalGrid` of cards
for the sections, `ListItem` rows inside a section, `SuggestionChip`s for the quick
answers, a `LinearProgressIndicator` for the reading progress, and a
`SmallFloatingActionButton` that takes the reader back to the top of the article.

The colours are the **platform's own role colours**, aliased for light and dark from
the same set the desktop shell and the Games Manager read, so the guide is a window of
the same system and not a foreign app on it. Dynamic colour is not adopted: the port
has no wallpaper-derived palette.

The **type scale is one step above Material's own**. Material's scale is a phone's
scale, and this guide is read on a monitor at arm's length -- 14sp body text is small
on a screen 1600 pixels wide. Every role is one step bigger and the line heights go
with it, because the line height is what makes a bigger font readable rather than
cramped. The icons grew with the text: the section glyphs are 28dp in a 48dp well,
the hero mark is 46dp in a 72dp square, and the app's own mark is Material's `menu_book`
glyph (`app/src/main/res/drawable/menu_book_24.xml`), white on the purple
`ic_launcher_background` as an adaptive icon.

## The rules it keeps

- **No permission, ever.** Every page is text that travels inside the APK. A help app
  that asked for a permission would ask for trust before it could show a word of it.
- **Nothing live.** The guide does not read the device: no property, no file, no
  network. What it says about the system is what the port's own documentation says,
  written down at the time the image was built.
- **Honest about the gaps.** The articles say what is not there yet, in the same words
  the port's documentation uses, because a guide that promises a feature the port does
  not have is worse than no guide.
