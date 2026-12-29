# AOPC Help

The offline user guide that ships with AOPC. It covers what the system is,
how the desktop behaves, how to run games and use the Game Manager, and what
to do when something goes wrong. It is a static app: it reads no property,
file or network, and asks for no permission.

Package `com.aopc.help`, module `AopcHelp`, signed with the platform key and
not privileged. Sources are Kotlin and Jetpack Compose with Material 3 from
the tree's own prebuilts.

## Layout

| Path | Responsibility |
|---|---|
| `app/src/main/java/com/aopc/help/MainActivity.kt` | Activity and theme entry point. |
| `HelpApp.kt` | App root: section/article navigation stack, back handling and search. |
| `HelpCatalog.kt` | Table of contents: 14 sections, 30 articles, reading order. |
| `HelpContent.kt` | Loads Markdown assets off the main thread and builds the search index. |
| `Markdown.kt` | Own Markdown reader: headings, paragraphs, lists, fenced code, notes, inline bold/italic/code. |
| `ArticleScreen.kt`, `ArticleFooter.kt` | Article renderer and previous/next links. |
| `HelpScreens.kt`, `HelpTheme.kt` | Table of contents, section and search screens; role colours and type scale. |
| `app/src/main/assets/help/*.md` | The 30 articles, one asset per article; the file stem is the catalog id. |
| `app/tests/MarkdownTest.kt` | Offline JVM tests for the Markdown reader. |

The reader deliberately handles only the constructs listed above: no tables,
images, links or HTML. Wrapped list continuation lines are joined into one
item. The articles are baked into the APK at build time, so a new article is
an asset file plus a `HelpCatalog.kt` entry.

## Build and check

```sh
./tools/stage-aopchelp.sh           # copy the app into android_17/vendor/aopc/aopchelp
./tools/typecheck-java.sh           # Kotlin/resources against the platform jar
./tools/test-help-markdown.sh       # offline JVM Markdown reader tests
./tools/build-aopchelp-apk.sh       # fast app-only build -> out/aopc-help/AopcHelp.apk
./build.sh android                  # shipping build
```

`stage-aopchelp.sh` refuses to overwrite a hand-edited staged tree and fails
if the module or articles are missing. The app-only APK is platform-signed
and verified to contain every article, but only `./build.sh android` puts the
app in the image. `./tools/precheck.sh` checks for staging drift.

## License

[AOPC Non-Commercial Share-Alike 1.0](LICENSE) - source-available,
non-commercial, share-alike; not OSI open source.
