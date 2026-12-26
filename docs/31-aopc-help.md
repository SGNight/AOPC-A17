# 31 — The AOPC Help app: the port's guide, in the port

## What it is

A system app that carries the port's own documentation to the person using the port.
It opens on a table of contents, and every page is a Markdown file that travels inside
the APK.

It is **not** a viewer for the wiki and not a copy of the wiki. The wiki
(`docs/`) is written for engineers who are changing the port: it carries the
measurements, the traps and the reasoning. The app carries the **user-facing** half of
the same knowledge -- what the system is, how the desktop behaves, what a game needs,
what to do when something is wrong -- and it carries a technical appendix for the
reader who wants to know what is under the hood.

The app is **static on purpose**. It reads no property, no file and no network, and it
asks for **no permission at all**: every page it shows is text in the APK. A help app
that asked for a permission would ask the user for trust before it could show a word of
it, and a guide that read the device would have to be a second app when the device
changed.

## Where it lives

| path | what |
|---|---|
| `aopc-help/` | the source of truth, at the repo root, outside the AOSP tree |
| `aopc-help/app/Android.bp` | the module: `AopcHelp`, Compose + Material 3 from the tree's prebuilts |
| `aopc-help/app/src/main/assets/help/` | the articles, one Markdown file each |
| `aopc-help/app/src/main/java/com/aopc/help/` | the Kotlin: the catalog, the reader, the screens |
| `aopc-help/aopc-help.mk` | the product package declaration |
| `tools/stage-aopchelp.sh` | stages the tree into `android_17/vendor/aopc/aopchelp/` |

It follows the pattern of the two apps the port already had (`aopc-keymapper` and
`aopc-widgets`): the sources sit at the repo root, a stage script copies them into
the AOSP tree, the product file declares the package, and `device.mk` inherits it.

## The build

```sh
./tools/stage-aopchelp.sh      # stage the tree into the AOSP copy
./build.sh android             # the build stages it again and refuses to drift
```

`build.sh android` stages the tree before lunch and compares the staged copy with the
source, because the failure this pattern exists to prevent is **silent**: a module
that is not in the build graph builds green and ships an image with no app at all
(measured with aopc-ui on 2026-10-09 and with the Games Manager on 2026-10-23). The
stage script refuses to overwrite a staged tree that was edited by hand, and it fails
when the module declaration or the articles are missing from the staged copy.

The app is an ordinary system app: **not privileged**, no allowlist entry, no
permission. It is signed with the platform key, like the port's other system apps, and
it asks for nothing that would need it.

### The app on its own

`tools/build-aopchelp-apk.sh` builds **only this app** -- aapt2, kotlinc with the
Compose plugin, d8, zipalign and apksigner -- into `out-aopchelp/AopcHelp.apk`, and
it asserts that every article is inside the APK before it signs it. It is the
**iteration** path, the way `tools/build-keymapper-apk.sh` is the Games Manager's: a
change to the reader or to a screen can be measured on the port in minutes instead of
rebuilding the tree around the module. The **shipping** path is still
`./build.sh android`.

## The look of it

Material 3 Expressive on the tree's own prebuilts: a `TopAppBar`, an adaptive
`LazyVerticalGrid` of cards for the sections, `ListItem` rows inside a section,
`SuggestionChip`s for the quick answers, a `LinearProgressIndicator` for the reading
progress, and a `SmallFloatingActionButton` back to the top. The colours are the
**platform's own role colours**, aliased for light and dark from the same set the
desktop shell and the Games Manager read; dynamic colour is not adopted, because the
port has no wallpaper-derived palette and a palette that changed with the wallpaper
would make this the only screen on the desktop that does not belong to it.

The **type scale is one step above Material's own**. Material's scale is a phone's
scale and this guide is read on a monitor at arm's length, where 14sp body text is
small on a screen 1600 pixels wide; every role is one step bigger and the line heights
go with it. The app's own mark is Material's `menu_book` glyph, drawn as a vector
(`res/drawable/menu_book_24.xml`) and used as an adaptive icon on the purple
`ic_launcher_background`.

## The reader

The Markdown reader is this tree's own (`Markdown.kt`), and it is small on purpose: the
writer and the reader live in the same repository, so a construct the reader does not
know is a construct nobody writes. It knows headings, paragraphs, bullet lists,
numbered lists, fenced code blocks, notes (`> `), and the bold, italic and code runs
inside a line. A list item that runs over the margin is **one** item: the reader joins
the wrapped line back, because a bullet and a stray paragraph read as two thoughts.
It never throws: an article that is malformed loses the malformed part and keeps
the rest.

The articles are **assets**, not resources. A resource would mean aapt2 giving every
file an id and the table of contents naming ids that change when a file is renamed; an
asset is a name in a directory, and the article's file name is the same thing as its
id.

## What the guide covers

The guide is **thirty articles** in **thirteen sections**, and it reads in the order a
person meets the system: getting started, the desktop, the keyboard and the mouse, apps
and files, **the Game Manager**, games and ARM apps, screen and graphics, the
hardware, root and updates, **the terminal**, logs and crashes, when something goes
wrong, and the technical appendix.

Two of the sections are the port's answer to the questions its own users actually
asked:

- **The Game Manager** — the app that maps the keys, starts the games and changes
  what the port says it is. The layouts are **files**, and the guide says which file,
  where it lives, and how to copy one out and put it back — with the checksum before
  and after, because a copy that silently did not happen is the failure that costs
  the most. The identity library is a file too, and the export and the import are
  described next to it.
- **The terminal** — Termux is the terminal this port ships, and the guide's
  commands are written for it. The section says how to get root in it (one tap in
  the KernelSU manager), how to read the system's own log, **where every log the
  port writes for itself is**, how to `grep` for the one line that matters in a
  million (`grep -i houdini` for the translator, `Fatal signal` for a native crash,
  `FATAL EXCEPTION` for a Java one), and where the port's own files are.

The guide's commands are **text**, like everything else in it: the app reads no
property, no file and no network, and it runs nothing. Every path and every command
in it was read out of the code that owns it, so a person who types one can check it
against the system it names.

## The gates

- `tools/typecheck-java.sh` compiles the Kotlin against the platform jar and the tree's
  Compose prebuilts, and links the resources with aapt2 -- seconds, not half an hour.
- `tools/precheck.sh` compares the staged tree with the source and warns when they
  have drifted.
- `tools/stage-aopchelp.sh` asserts that the module and at least one article are in
  the staged copy.
- `tools/test-help-markdown.sh` runs the **reader's own tests** on the host JVM. The
  reader has no Android in it -- no imports, no framework, no Compose -- so it runs
  like the Games Manager's model tests do. It is the app's only real logic and it is
  a parser, and it had a bug once already (the whole article came out as one
  paragraph) that nothing in the tree would have said so.

## Measured on the port

The app was built with the app-only path, platform-signed, and installed on the port on
2026-12-10: `adb install -r` answers **Success**, `pm list packages` shows
`package:com.aopc.help`, and the task runs as a **freeform** window with
`topResumedActivity=com.aopc.help/.MainActivity`. Every screen was looked at on the
port's own screen: the table of contents, a section, an article, and the search.

Three defects were found by looking and fixed:

- The root content colour was **black on a dark surface**, because
  `LocalContentColor` defaults to black outside a `Card` or a `Scaffold`. The root is a
  `Surface` now, with the background and its own content colour.
- The Markdown reader **never split the article into lines**: the source's `split`
  carried an escaped newline that never became one, so every article was a single
  paragraph and rendered as raw Markdown. It reads `source.lines()` now, and the
  source is written without a single backslash -- a backslash is a character that has
  to survive every step between the editor and the file, and the character number is
  the one form of it that cannot be mangled on the way.
- The search's snippets showed **raw Markdown**, because a snippet is a slice of the
  source and the source is Markdown. A snippet starts at a line boundary now, loses
  its leading markers and is rendered with the same inline runs as the article.

The `SearchBar` of Material 3 was tried and dropped: in material3 1.5.0-alpha16 it
renders as a centred popup and loses its content when it is used on its own. The
search is the app bar's own field now, which is the pattern the search is in every
other app.

## The navigation

An article is read, not looked up: the guide is **one list**, so every article knows
the one before it and the one after it. The end of an article carries both --
**Previous** on the left, **Next** on the right, each with the neighbour's own title
under it -- and the app bar carries a forward arrow for a reader who would rather
read on than go back. The back arrow in the app bar stays, and it walks back through
the articles the reader has been through: opening the next one pushes onto the stack
rather than replacing it.

The side that does not exist is simply not there: the first article has no Previous
and the last has no Next.

## What is not claimed

- **The port does not run it yet.** The app was installed on the port by hand, from
  the app-only path. The shipping path has now carried it: the image of 2026-12-25 was
  built with `./build.sh android` + `./build.sh image`, the module was built by Soong
  in the graph like everything else, and `AopcHelp.apk` is in the image. What is not
  claimed is that the **port** runs it: the port's own disk was not touched, so the
  machine still runs the image of 2026-12-23.
- The articles are written from the documentation as it stands on 2026-12-24. A page
  that says a feature is missing is a page that will be wrong the day the feature
  lands, and the app has no mechanism to say so: it is static, and the fix is an
  edit to the Markdown file and a new image. The **fan and the ACPI errors** page
  in particular describes a fix that is in the port's own kernel series: a machine
  on an image built before that series has the old kernel until it is rebuilt.
- The guide is **not** a replacement for the wiki. Where the wiki measures a thing,
  the app says what the measurement means for the person using the system.
