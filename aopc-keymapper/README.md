# Games Manager

The app side of the AOPC game key mapper: it picks a game, stages one of its two input profiles
into the framework (`system_server` does the actual injection) and launches the game — full screen
by default, or in a desktop window if the user turns the Fullscreen switch off.

Sources are Kotlin, and the module is `GamesManager` in `app/Android.bp`. The screens are
Jetpack Compose with Material 3, from the tree's own prebuilts; the live overlay is still
built on the framework's own views, because it lives in a `WindowManager` window that the
engine injects its touches into. The app's model — the wire format the engine reads, the
sensitivity arithmetic and the geometry — is in the app's **own native library**
(`app/src/main/cpp`, C), so a change to it costs an `adb install -r` and not an Android build.

It is installed from `device.mk` as a priv-app, so it holds the platform
certificate those framework calls require.

| file | what it does |
|---|---|
| `MainActivity` | preset controls, then every app with a launcher entry |
| `GameActivity` | the game's two profiles, the Fullscreen switch, and Launch (arms the mapping, then launches) |
| `MapperService` | the live overlay: the floating bar, the on-screen controls, the zone overlay, the map editor, the status poll |
| `MapDocument` | one game layout, in exactly the schema the engine parses |
| `app/src/main/cpp/aopc_model.c` | the model: the wire format the engine reads, the sensitivity arithmetic, the geometry — plain C, no Android in it |
| `app/src/main/cpp/jni_bridge.c` | the only file that knows what a `JNIEnv` is |
| `Profiles` | which slot is live, and where a document comes from |
| `Catalog` | loads, validates, fetches, imports and resets `keymaps.json` |
| `res/raw/keymaps.json` | the presets this build ships |
| `tools/check-keymaps.py` | offline validator for that file |

## Signing

Two builds, two keys, and the difference matters.

| build | key | what it is |
|---|---|---|
| the system build | the **platform key** | the mapper. The framework's calls sit behind a signature permission, and only the platform certificate holds it. |
| `--release` | a key of **your own** | the launcher and the presets, signed with a key a store will accept. |

```sh
./tools/build-keymapper-apk.sh              # platform-signed, the one in the image
./tools/build-keymapper-apk.sh --release    # your key, for a store
```

The platform key is **public and shared**: anyone can sign an app with it, and Google
rejects uploads signed with it. That is why the release build exists. Its keystore is
created on first use outside the repository — it is a key, and keys do not get committed —
and `AOPC_KEYMAPPER_KEYSTORE` and `AOPC_KEYMAPPER_KEYSTORE_PASSWORD` point it elsewhere.
Keep a copy of it: a store upload key that is lost is an app that can never be updated
again.

**A release copy cannot be the mapper.** The framework calls are behind the platform
signature, so a copy signed with your key is refused them, and the app says so on screen
rather than pretending to work. The mapper is the system build.

## Preset catalog

`keymaps.json` holds every preset: one entry per package, two slots per entry, each slot an
engine document verbatim.

```json
{
  "version": 1,
  "layouts": {
    "com.example.game": {
      "desktop": {"bindings": [{"key": "KEYCODE_W", "type": "joystick", "stick": 0,
                                "x": 0.14, "y": 0.72, "r": 0.11, "dx": 0, "dy": -1}]},
      "gamepad": {"bindings": [{"key": "AXIS_X+", "type": "joystick", "stick": 0,
                                "x": 0.14, "y": 0.72, "r": 0.11, "dx": 1, "dy": 0}]}
    },
    "default": {
      "desktop": {"bindings": []},
      "gamepad": {"bindings": []}
    }
  }
}
```

Binding keys are `KEYCODE_*`, `MOUSE_LEFT|RIGHT|MIDDLE|MOVE`, `WHEEL_UP|DOWN`, or a gamepad axis
as `AXIS_<NAME>[+-]` (`AXIS_X+`, `AXIS_RTRIGGER-`). Types are `tap` (default), `hold`, `toggle`,
`rapid`, `joystick`, `aim`, `swipe`, `pov`, `shoot`, `free look`, `zoom`, `multiply`, `order`,
`recoil`, `precision`. `x`, `y`, `r` are fractions of the panel; `dx`, `dy` point a stick or a swipe -- and on a
`recoil`, `dx` is the rate the view is pulled down while the key is held, as a fraction of the
screen a second (0 to 0.5, 0.05 by default). A `precision` has no numbers of its own: it is a key
that halves the look while it is held -- Panda's precise aim -- and the half is Panda's own.
`KEYCODE_HOME` and `KEYCODE_BACK` are ignored by the engine on purpose.

The same key may appear twice: the engine keeps every binding a keycode owns and fires all of
them, so one press can cover two places. The editor's "more positions" makes the second binding.

A binding may name the modifier that has to be held for it — `KEYCODE_SHIFT_LEFT` and the other
seven the engine reads as a meta-state bit.

`"default"` is a package name no app can have, which is what makes it a fallback: a game with no
entry of its own still gets a working layout. Both catalogs are asked in the order fetched
`<pkg>`, shipped `<pkg>`, fetched `default`, shipped `default` — specificity first, then recency.

### Which document wins

A slot is resolved once, when the game is launched:

1. `files/maps/<package>/<slot>.json` — the user's own layout, once the editor writes one
2. `files/keymaps.json` — fetched by **Fetch** or imported by **Import**
3. `res/raw/keymaps.json` — the copy in the APK

Each catalog is asked for the game's own package first and for `"default"` second. **Reset
presets** deletes only the second of the three; the shipped copy and the user's layouts stay.

### Hosting

The URL is `res/values/config.xml:catalog_url`, and it points at the raw copy of
`app/src/main/res/raw/keymaps.json` on `main`, so editing the shipped file edits what devices
fetch. A fork only changes that one string. The URL must be reachable without credentials;
otherwise users import the file by hand.

Fetch and import validate the whole file before replacing the previous copy (the read is capped at
1 MiB, it must parse, and every `layouts.<pkg>.<slot>` needs a `bindings` array), so a bad download
costs nothing. The file is data, not code, and stays unsigned.

A slot that no layer has resolves to an empty document, which the engine accepts without an error,
so **Launch** refuses to arm it and says "No preset for this game in the catalog" rather than
report "Mapping on" over a map that does nothing.

Validate before committing a catalog change:

```sh
tools/check-keymaps.py                # app/src/main/res/raw/keymaps.json
tools/check-keymaps.py other.json     # any other catalog
```

It checks the schema, the key families, the `type` names, the modifier names, and — when run inside the
AOSP tree — that every `KEYCODE_*` is a real `KeyEvent` constant, because the engine drops an
unknown keycode without a log line. A duplicated key is a warning, not an error: the engine fires
every binding a keycode owns, so one key in two places is legal.
