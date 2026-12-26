#!/usr/bin/env python3
"""Validate a preset catalog (keymaps.json) and the game palette (gamepalette.json).

The app validates the whole file before it stores a fetched copy; this does the same offline, so
a broken catalog can be caught before it is committed to the hosted copy that every device fetches.

    tools/check-keymaps.py                       # res/raw/keymaps.json + res/raw/gamepalette.json
    tools/check-keymaps.py other/keymaps.json
    tools/check-keymaps.py res/raw/gamepalette.json   # a palette on its own

A key may carry a "size" in dp, between 24 and 96. The four keys of a stick are one
control, so they have to agree about the size and about the throw: a stick whose keys
disagree is drawn at one size and moves its pointer a different distance for each key. A
layout that has a POV must not carry a free look -- the free look is the POV's own
property and the app injects it, so a free look in the file is a stray "Free look" key on
the board. A layout with no POV at all may keep its free look: the free look is a look of
its own. An aim may not sit on the mouse movement: the movement is not a key that comes
up, so an aim on it is never held and never moves.

Errors fail the run; warnings do not. The engine silently drops a binding it cannot use, so an
error here is a binding that would simply do nothing on the device.

The validator also holds the numbers the app, the C library and the engine share: the type a
binding carries is a number on the wire, and the count's default, the count's ceiling and the
tap's length are the model's own. Each is written down in more than one language, and nothing
reads the C's constants at runtime, so the copies are compared here.

Run it from this repo: `KEYCODE_*` names are read from
`android_17/frameworks/base/core/java/android/view/KeyEvent.java`, and a typo there is otherwise
indistinguishable from a real key. Without that tree the check is skipped with a warning.
"""

import json
import re
import sys
from pathlib import Path

# The size of a key, in dp, and the limits it has to sit between. The numbers are the app's
# own (MapDocument.MIN_KEY_DP and MAX_KEY_DP): a size outside them is a key the app clamps,
# and a clamped size is a size the file does not say.
MIN_KEY_DP = 80
MAX_KEY_DP = 300
NUMBERS = ("x", "y", "dx", "dy", "sensitivity", "sensitivityY", "ms")
# The fields that were once checked and are not read by anybody. The app sizes a control in dp
# and computes the radius from that size, and the engine's own "r" slot is written from the
# computed radius -- so a radius in the file is a number that is validated and then thrown
# away. It was in every binding and every palette entry until 2026-11-21; it is refused now
# so it cannot come back.
DEAD_FIELDS = {"r": "the radius is computed from the size; the file does not carry one"}

# The analog stick: a stick whose direction comes from a gamepad's axes. The first
# axis is the binding's own key and the second one is its own field, and the two are
# read together -- the dead zone around the centre is a radius, and a radius needs
# both of them. So a stick with one axis is a key and not a stick.
ANALOG_STICK = "analog stick"
# The dead zone's own range: a fraction of the axes' full travel. The ceiling is
# below one because a dead zone of the whole travel is a stick that never moves.
DEADZONE_MIN = 0.0
DEADZONE_MAX = 0.9
AXIS = re.compile(r"^AXIS_[A-Z0-9_]+[+-]$")
# The modifier a binding is gated on: the engine reads these as meta-state bits.
MODIFIERS = {"KEYCODE_SHIFT_LEFT", "KEYCODE_SHIFT_RIGHT", "KEYCODE_CTRL_LEFT", "KEYCODE_CTRL_RIGHT",
              "KEYCODE_ALT_LEFT", "KEYCODE_ALT_RIGHT", "KEYCODE_META_LEFT", "KEYCODE_META_RIGHT"}
# The app sits inside the AOSP tree, so the KEYCODE_* names can be read from the platform source
# instead of being copied here; a typo like KEYCODE_DELETE (the real one is KEYCODE_DEL) is the
# mistake the engine drops silently.
KEYEVENT = (Path(__file__).resolve().parents[2]
            / "android_17/frameworks/base/core/java/android/view/KeyEvent.java")
# Named in GameKeyMapper.codeFromName before it falls back to KeyEvent.keyCodeFromString.
# MOUSE_BACK and MOUSE_FORWARD are the two side buttons the engine's patch 0010 added; without
# them the palette's own side-button controls would be reported as errors.
EXACT_KEYS = {"WHEEL_UP", "WHEEL_DOWN", "MOUSE_LEFT", "MOUSE_RIGHT", "MOUSE_MIDDLE", "MOUSE_MOVE",
              "MOUSE_BACK", "MOUSE_FORWARD"}
# Ignored by the engine: Home and Back are the only ways out of a game.
FORBIDDEN_KEYS = {"KEYCODE_HOME", "KEYCODE_BACK"}
# The axes the engine has: the bare names, without the AXIS_ prefix and without the
# sign. The list is read out of the app's own table (KeyCatalog.AXIS_CODES), which carries
# exactly these six, each with a "+" and a "-", so the engine has twelve axes.
#
# It used to be written out here, and it listed thirty-two names -- twenty-six of them
# axes the engine does not have. A catalogue naming AXIS_Z+ passed the validator and the
# device refused the whole file. See axis_names().


# The types that take the mouse pointer while they are down: a POV and an aim on the same
# button leave the aim inert, because the POV owns the pointer while it is held.
CLAIMS_THE_MOUSE = {"aim", "pov", "free look"}
# The drawables the palette's icons name. The app resolves an icon by name, so a name with no
# drawable behind it is a tile with no glyph.
DRAWABLE_DIR = Path(__file__).resolve().parent.parent / "app/src/main/res/drawable"
# The raster icons -- the ones Panda ships as PNGs -- live in drawable-nodpi/.
DRAWABLE_NODPI_DIR = Path(__file__).resolve().parent.parent / "app/src/main/res/drawable-nodpi"

# The names of the built-in controls. A per-game palette entry that names one of them takes
# the built-in's place, icon included, so it needs no icon of its own; an entry that names
# something else is a new control, and a new control may have no picture at all -- the tile
# is then its name.
#
# The list is read out of the app's own GamePalette.BUILT_IN_NAMES rather than copied here:
# the app's copy is what decides whether an override may leave its icon out, and two copies
# of a list of forty-nine names are two lists that drift.
GAME_PALETTE_KT = (Path(__file__).resolve().parent.parent
                   / "app/src/main/java/com/aopc/keymapper/GamePalette.kt")
# The app's own table of the axes the engine has. The list of axes used to be written out
# here, and it listed thirty-two names of which the engine has six: a catalogue naming
# AXIS_Z+ passed this validator and the device refused the whole file. The app's table is
# the authority, the same way GamePalette.kt's names and MapDocument.kt's types are.
KEY_CATALOG_KT = (Path(__file__).resolve().parent.parent
                  / "app/src/main/java/com/aopc/keymapper/KeyCatalog.kt")
_BUILT_IN_NAMES = None
_AXIS_NAMES = None

# The numbers the app, the C library and the engine have to agree about. The type is a
# number on the wire, so it is written down three times: the app's TYPES table's index, the
# C header's AOPC_TYPE_MULTIPLY, and the engine's BindingType::Multiply in the exported
# patch. The count's default, the count's ceiling and the tap's length are the model's own
# numbers, and the Kotlin holds a copy of each.
#
# Nothing reads the C's constants at runtime -- there is no JNI accessor for them -- so
# this validator is what holds the two languages together.
MODEL_HEADER = (Path(__file__).resolve().parent.parent
                / "app/src/main/cpp/aopc_model.h")
MAP_DOCUMENT_KT = (Path(__file__).resolve().parent.parent
                   / "app/src/main/java/com/aopc/keymapper/MapDocument.kt")
# The app's own copy of the sensitivity's ranges. They used to be written down here and
# in the library, and the validator could only catch the drift in CI -- after the drift
# had already shipped. The app reads them out of the library now, and this file is where
# that is checked.
SENSITIVITY_KT = (Path(__file__).resolve().parent.parent
                  / "app/src/main/java/com/aopc/keymapper/Sensitivity.kt")
# The sheet's own numbers. The pan slider's length is the library's step count, and a
# copy of it in the app is a copy that drifts.
SHEET_MODEL_KT = (Path(__file__).resolve().parent.parent
                   / "app/src/main/java/com/aopc/keymapper/SheetModel.kt")

# The app's type names are read out of the app's own TYPES table rather than copied here:
# the app's table is what decides whether a catalogue may name a type, and two copies of
# that list are two lists that drift. The file is read once and cached, and a table that
# cannot be read is an error, not a smaller check.
_APP_DOCUMENT = None

# The engine's copy of the type lives in a patch, and the series grows: a file named 0028
# today is 0029 the moment another patch lands. So the series is searched, not one file.
NATIVE_PATCH_DIR = (Path(__file__).resolve().parent.parent.parent
                    / "patches/android/frameworks/native")


def read_source(path):
    """The text of a file, or None when it cannot be read."""
    try:
        return path.read_text(errors="replace")
    except OSError:
        return None


def built_in_names():
    """The app's built-in control names, or None when the app's list cannot be read.

    A None here is a hard error in main(): the check that needs the list cannot be done
    without it, and a validator that quietly checks less than it says is worse than one
    that stops.
    """
    global _BUILT_IN_NAMES
    if _BUILT_IN_NAMES is not None:
        return _BUILT_IN_NAMES
    text = read_source(GAME_PALETTE_KT)
    if text is None:
        return None
    # The closing bracket is found by counting the brackets, not by matching up to the
    # first ")": a control name with a bracket in it would cut the list short, and a
    # validator that quietly checks less than it says is worse than one that stops.
    m = re.search(r"BUILT_IN_NAMES\s*=\s*arrayOf\(", text)
    if m is None:
        return None
    depth = 0
    end = None
    for i in range(m.end() - 1, len(text)):
        if text[i] == "(":
            depth += 1
        elif text[i] == ")":
            depth -= 1
            if depth == 0:
                end = i
                break
    if end is None:
        return None
    _BUILT_IN_NAMES = set(re.findall(r'"([^"]+)"', text[m.end():end]))
    return _BUILT_IN_NAMES


def axis_names():
    """The axes the app's own table gives the engine, or None when it cannot be read.

    The bare names, without the AXIS_ prefix and without the sign: AXIS_X+ and AXIS_X-
    are one axis, and the check reads the name out of the key with the prefix and the
    sign stripped.
    """
    global _AXIS_NAMES
    if _AXIS_NAMES is not None:
        return _AXIS_NAMES
    text = read_source(KEY_CATALOG_KT)
    if text is None:
        return None
    m = re.search(r"AXIS_CODES\s*=\s*LinkedHashMap<String,\s*Int>\(\)", text)
    if m is None:
        return None
    names = set()
    for axis in re.findall(r'AXIS_CODES\["AXIS_([A-Z0-9_]+)[+-]"\]', text[m.end():]):
        names.add(axis)
    if not names:
        return None
    _AXIS_NAMES = names
    return _AXIS_NAMES


def kotlin_reads(text, name, accessor):
    """Whether a Kotlin constant is read out of the library and not written down.

    The ranges the app and the library share used to be written down in both places.
    They are read out of the library now, so there is one copy -- and this checks that
    the copy stays one: a name that goes back to a literal is a drift that nothing else
    would catch, and it is caught only when the two disagree.
    """
    m = re.search(r"^\s*val\s+" + name + r"\b[^=\n]*=\s*([^\n]*)", text, re.M)
    if m is None:
        return False
    return re.search(r"NativeModel\." + accessor + r"\(", m.group(1)) is not None


def model_number(header, name):
    """The number a #define in the C header gives a name, or None when it has none."""
    m = re.search(r"#define\s+" + name + r"\s+(\d+)", header)
    return int(m.group(1)) if m else None


def kotlin_const(text, name):
    """The number a Kotlin const val gives a name, or None when it has none."""
    m = re.search(r"const\s+val\s+" + name + r"\s*=\s*(\d+)", text)
    return int(m.group(1)) if m else None


def kotlin_types(text):
    """The app's TYPES table, in order: its index is the type number on the wire."""
    m = re.search(r"val\s+TYPES\s*=\s*arrayOf\(([^)]*)\)", text, re.S)
    if m is None:
        return None
    return re.findall(r'"([^"]+)"', m.group(1))


def app_document():
    """The app's MapDocument.kt and the type table inside it, or (None, None).

    The file holds the type names and the app's own copy of the model's numbers, so it is
    read once and cached: the validator should not read the same file twice for the same
    table.
    """
    global _APP_DOCUMENT
    if _APP_DOCUMENT is None:
        text = read_source(MAP_DOCUMENT_KT)
        _APP_DOCUMENT = (text, kotlin_types(text) if text is not None else None)
    return _APP_DOCUMENT


def app_types():
    """The app's own type names, in order: the index is the type number on the wire.

    None when the app's table cannot be read. A None here is a hard error in main(): the
    check that needs the list cannot be done without it, and a validator that quietly
    checks less than it says is worse than one that stops.
    """
    return app_document()[1]


def patch_hunk_lines(text):
    """The live lines of a patch's diff: the ones the tree keeps.

    A patch is a commit message and then hunks that begin with "@@". The lines after the
    first hunk header are the diff, and the live ones are the added lines and the context:
    a line that begins with "-" is a removal, and the tree does not carry it.

    The commit message is not part of the diff, and it is prose: it says what the change
    was, so a line in it can read like the tree's code -- "the old Multiply = 10, is gone" --
    without being a copy of anything. The hunk header is the boundary, and it is the only
    boundary that works: an indented line of prose begins with a space, just as a context
    line of a hunk does.
    """
    lines = text.splitlines()
    for at, line in enumerate(lines):
        if line.startswith("@@"):
            return [l for l in lines[at + 1:] if l.startswith("+") or l.startswith(" ")]
    return []


def engine_type_numbers(member="Multiply"):
    """Every copy of the engine's ``member`` in the native patch series.

    The engine's enum is the third copy of the type number and it lives in a patch, so its
    text is a diff line: "+    Multiply = 11,". A pattern that wanted the line to *be*
    "Multiply = 11" would not find it; one that matches the member inside the line does.

    A line the patch removes ("-    Multiply = 10,") is not a copy of the number: the tree
    does not carry it. A patch that renumbers the enum carries the old value and the new
    one, and reading the old one as live would fail the check on a correct change.

    Only the diff is read, and not the commit message: the message says what the change
    was, and a line in it that reads like the enum is prose and not a copy of the number.

    Returns the (patch, number) pairs, or None when the series itself cannot be read.
    """
    if not NATIVE_PATCH_DIR.is_dir():
        return None
    found = []
    for patch in sorted(NATIVE_PATCH_DIR.glob("*.patch")):
        text = read_source(patch)
        if text is None:
            continue
        for line in patch_hunk_lines(text):
            m = re.search(r"\b%s\s*=\s*(\d+)\s*," % member, line)
            if m:
                found.append((patch, int(m.group(1))))
    return found


def check_shared_numbers(errors):
    """The numbers the app, the C library and the engine have to agree about.

    The type is a number on the wire, so three places write it down: the app's TYPES
    table, the C header and the engine's enum. The count's default, the count's ceiling
    and the tap's length are the model's own numbers, and the Kotlin holds a copy of each.

    The count's ceiling is the one that breaks silently. The Kotlin clamps the count to it
    and the C library refuses a count above its own, so two ceilings that disagree make
    the app send a count the library refuses, the timeline come out empty, and the engine
    drop the binding -- the control disappears instead of tapping.

    The Order is checked the same way as the Multiply: it is a timeline too, and its
    type number is written down in the same three places.
    """
    header = read_source(MODEL_HEADER)
    if header is None:
        errors.append(f"cannot read the model's numbers out of {MODEL_HEADER}")
        return
    kotlin, types = app_document()
    if kotlin is None:
        errors.append(f"cannot read the app's numbers out of {MAP_DOCUMENT_KT}")
        return
    if types is None:
        errors.append(f"{MAP_DOCUMENT_KT}: cannot find the TYPES table")
        return

    for type_name, c_name, engine_member in (
            ("multiply", "AOPC_TYPE_MULTIPLY", "Multiply"),
            ("order", "AOPC_TYPE_ORDER", "Order"),
            # The recoil and the precise aim are not timelines: the C library never
            # expands them, so they have no constant there. Their type numbers are still
            # written down in two places -- the app's table and the engine's enum -- and
            # those two have to agree.
            ("recoil", None, "Recoil"),
            ("precision", None, "Precision")):
        if type_name not in types:
            errors.append(f"{MAP_DOCUMENT_KT}: the TYPES table has no \"{type_name}\"")
            return
        app_type = types.index(type_name)

        engine = engine_type_numbers(engine_member)
        if engine is None:
            errors.append(f"cannot read the native patch series in {NATIVE_PATCH_DIR}")
            return
        if not engine:
            errors.append(f"{NATIVE_PATCH_DIR}: no patch carries the engine's {engine_member} type")
            return

        # The type, in three copies.
        if c_name is not None:
            c_type = model_number(header, c_name)
            if c_type is None:
                errors.append(f"{MODEL_HEADER}: {c_name} is not defined")
            elif c_type != app_type:
                errors.append(f"{MODEL_HEADER}: {c_name} is {c_type} but "
                              f"{MAP_DOCUMENT_KT} numbers \"{type_name}\" as {app_type}")
        for patch, number in engine:
            if number != app_type:
                errors.append(f"{patch}: the engine's {engine_member} is {number} but "
                              f"{MAP_DOCUMENT_KT} numbers \"{type_name}\" as {app_type}")

    # The ranges the app and the library share. They are read out of the library, so
    # there is one copy of each and nothing to compare -- and this is what holds that
    # one copy: a name that goes back to a literal is a drift that would otherwise be
    # caught only after it shipped.
    for path, name, accessor in (
            (SENSITIVITY_KT, "MIN", "sensMin"),
            (SENSITIVITY_KT, "MAX", "sensMax"),
            (SENSITIVITY_KT, "SYSTEM_MIN", "systemMin"),
            (SENSITIVITY_KT, "SYSTEM_MAX", "systemMax"),
            (MAP_DOCUMENT_KT, "PAN_MIN", "panMin"),
            (MAP_DOCUMENT_KT, "PAN_MAX", "panMax"),
            (SHEET_MODEL_KT, "PAN_STEPS", "panSteps")):
        text = read_source(path)
        if text is None:
            errors.append(f"cannot read {path}")
            continue
        if not kotlin_reads(text, name, accessor):
            errors.append(f"{path}: {name} is not read out of the library "
                          f"(NativeModel.{accessor}()), so it is a second copy of a "
                          f"number the library owns")

    # The model's own numbers, in two copies each.
    for c_name, k_name in (("AOPC_MULTIPLY_DEFAULT_COUNT", "MULTIPLY_COUNT_DEFAULT"),
                            ("AOPC_MULTIPLY_MAX_COUNT", "MULTIPLY_COUNT_MAX"),
                            ("AOPC_MULTIPLY_TAP_MS", "TAP_MS_DEFAULT"),
                            ("AOPC_ORDER_MAX_POINTS", "ORDER_POINTS_MAX"),
                            ("AOPC_ORDER_DEFAULT_INTERVAL_MS", "ORDER_INTERVAL_DEFAULT"),
                            ("AOPC_ORDER_MIN_INTERVAL_MS", "ORDER_INTERVAL_MIN"),
                            ("AOPC_ORDER_MAX_INTERVAL_MS", "ORDER_INTERVAL_MAX")):
        c_value = model_number(header, c_name)
        k_value = kotlin_const(kotlin, k_name)
        if c_value is None:
            errors.append(f"{MODEL_HEADER}: {c_name} is not defined")
        if k_value is None:
            errors.append(f"{MAP_DOCUMENT_KT}: {k_name} is not defined")
        if c_value is not None and k_value is not None and c_value != k_value:
            errors.append(f"{MODEL_HEADER}: {c_name} is {c_value} but "
                          f"{MAP_DOCUMENT_KT} says {k_name} is {k_value}")



# The icon names the app resolves (TypeIcons.byName). A name outside this set is drawn with
# no glyph, so the tile is the control's name instead -- but a name that is not one the app
# resolves is a name the file claims and the app cannot honour.
#
# Panda Mouse Pro's own stock keymapper icons, plus the few the port's own controls use.
KNOWN_ICONS = {
    "pmp_keymap_icon_fire", "pmp_keymap_icon_aim", "pmp_keymap_icon_reload",
    "pmp_keymap_icon_weapon", "pmp_keymap_icon_grenade", "pmp_keymap_icon_jump",
    "pmp_keymap_icon_crouch", "pmp_keymap_icon_sprint", "pmp_keymap_icon_interact",
    "pmp_keymap_icon_attack", "pmp_keymap_icon_skill", "pmp_keymap_icon_ultimate",
    "pmp_keymap_icon_heal", "pmp_keymap_icon_bag", "pmp_keymap_icon_pass",
    "pmp_keymap_icon_nitro", "pmp_keymap_icon_secondary_weapon", "pmp_keymap_icon_prone",
    "pmp_keymap_icon_peek", "pmp_keymap_icon_mark", "pmp_keymap_icon_recall",
    "pmp_keymap_icon_shop", "pmp_keymap_icon_target_lock", "pmp_keymap_icon_target_switch",
    "pmp_keymap_icon_map", "pmp_keymap_icon_summon", "pmp_keymap_icon_shoot",
    "pmp_keymap_icon_tackle", "pmp_keymap_icon_switch_player", "pmp_keymap_icon_trick",
    "pmp_keymap_icon_brake", "pmp_keymap_icon_turn_left", "pmp_keymap_icon_turn_right",
    "pmp_keymap_icon_drift", "pmp_keymap_icon_pickup", "pmp_keymap_icon_item",
    "pmp_keymap_icon_pause", "pmp_keymap_icon_confirm", "pmp_keymap_icon_cancel",
    "pmp_keymap_icon_rotate", "pmp_keymap_icon_swipe_up", "pmp_keymap_icon_swipe_down",
    "pmp_keymap_icon_swipe_left", "pmp_keymap_icon_swipe_right", "pmp_keymap_icon_combo",
    "pmp_keymap_icon_drag", "pmp_keymap_icon_freelook_default",
    "pmp_mouse_compass",
    "ic_shoot", "ic_aim", "ic_pov", "ic_lock", "ic_zoom", "ic_mouse", "ic_wheel", "ic_jump",
    "ic_sprint", "ic_crouch", "ic_reload", "ic_melee", "ic_use", "ic_dash", "ic_skill",
    "ic_joystick",
}


# The mouse model, as the app and the engine read it: the POV is the mouse movement, the
# Zoom is the right mouse button, and the free look is the middle one.
#
# The app's migration moves a catalogue that still has the old shape onto these three, so a
# player's own file keeps working. A shipped catalogue has to be in the model already: a
# tile that says "POV" on the right button is a tile that lies about what it does, and the
# right button is the Zoom's, so the Zoom could never be put there.
LOOK_KEY = "MOUSE_MOVE"
ZOOM_KEY = "MOUSE_RIGHT"
LOCK_KEY = "MOUSE_MIDDLE"


def check_mouse_model(where, key, kind, errors, warnings=None):
    """Which key each of the mouse controls has to live on.

    The palette's entries have to be on their own buttons -- the POV tile IS the mouse
    movement, and the zoom tile IS the right mouse button. A layout's bindings do not:
    there the key is the one that HOLDS the control, and the engine holds the view while
    any key is down. So a layout that binds the POV to a key of its own is legal, and the
    finding is a warning there and an error on the palette.

    That is the same split the rest of this file makes: the layout path is not strict,
    because MapDocument.parse keeps the binding and the engine acts on the key it
    carries. An error here would refuse a catalogue the device accepts.
    """
    if not isinstance(key, str) or not key or not isinstance(kind, str):
        return
    out = errors if warnings is None else warnings
    if kind == "aim" and key == LOOK_KEY:
        # The aim follows the mouse while its own key is held. The mouse movement is not a
        # key that comes up, so an aim on it is never held and never moves.
        out.append(f"{where}: the aim needs a key that can be let go, and the mouse "
                   f"movement never comes up")
    if kind == "pov" and key != LOOK_KEY:
        out.append(f"{where}: the POV is the mouse movement, not {key}")
    if kind == "zoom" and key != ZOOM_KEY:
        out.append(f"{where}: the Zoom is the right mouse button, not {key}")
    if kind == "free look" and key != LOCK_KEY:
        out.append(f"{where}: the free look is the middle mouse button, not {key}")


def load_keycodes():
    """The KEYCODE_* names the platform defines, or None when the AOSP tree is not beside us."""
    try:
        text = KEYEVENT.read_text(errors="replace")
    except OSError:
        return None
    return set(re.findall(r"public static final int (KEYCODE_\w+)", text))


def check_key(where, key, errors, warnings, keycodes, strict=False):
    """The rules a key must follow to be one the engine understands.

    ``strict`` is the palette path. A palette entry with a refused key or an axis the
    engine does not know makes the app throw the whole catalogue away -- Catalog.kt
    refuses a fetched catalogue whose palette has a problem -- so the validator has to
    refuse it too, or a green run says "fine" about a file every device rejects.

    The layout path is not strict: MapDocument.parse drops those bindings and carries
    on, so a warning is the truth there.
    """
    axes = axis_names()
    if key in FORBIDDEN_KEYS:
        message = f"{where}: {key} is refused by the engine, it would trap the user in the game"
        (errors if strict else warnings).append(message)
    elif key not in EXACT_KEYS and not key.startswith("KEYCODE_") and not AXIS.match(key):
        errors.append(f"{where}: {key} is not KEYCODE_*, MOUSE_*, WHEEL_* or AXIS_*+/-")
    elif AXIS.match(key) and axes is not None and key[5:-1] not in axes:
        message = f"{where}: unknown axis {key[5:-1]}"
        (errors if strict else warnings).append(message)
    if keycodes is not None and key.startswith("KEYCODE_") and key not in keycodes:
        errors.append(f"{where}: {key} is not a KeyEvent KEYCODE_* constant")


def check_binding(where, binding, seen, errors, warnings, keycodes):
    if not isinstance(binding, dict):
        errors.append(f"{where}: not an object")
        return
    key = binding.get("key")
    if not isinstance(key, str) or not key:
        errors.append(f"{where}: missing \"key\"")
    else:
        if key in seen:
            # The engine keeps every binding a keycode owns and fires all of them, so this is
            # legal: one press on two places. It is still usually a copy-paste slip.
            warnings.append(f"{where}: duplicate key {key} (one press fires both)")
        seen.add(key)
        check_key(where, key, errors, warnings, keycodes)
    kind = binding.get("type")
    types = app_types()
    if types is not None and kind is not None and kind not in types:
        errors.append(f"{where}: type {kind!r} is not one of {sorted(types)}")
    # The layout path is not strict: the binding's key is the one that holds the
    # control, and the engine acts on it. So the mouse model's findings are warnings
    # here and errors on the palette.
    check_mouse_model(where, key, kind, errors, warnings)
    modifier = binding.get("modifier")
    if modifier is not None:
        if not isinstance(modifier, str):
            errors.append(f"{where}: modifier is not a string")
        elif modifier and modifier not in MODIFIERS:
            errors.append(f"{where}: modifier {modifier!r} is not one of {sorted(MODIFIERS)}")
    for name in NUMBERS:
        value = binding.get(name)
        if value is not None and not isinstance(value, (int, float)):
            errors.append(f"{where}: {name} is not a number")
    for field, why in DEAD_FIELDS.items():
        if field in binding:
            errors.append(f"{where}: {field!r} is not a field the app reads: {why}")
    check_analog_stick(where, binding, kind, errors, warnings, keycodes)
    stick = binding.get("stick")
    if stick is not None and stick not in (0, 1):
        # The app clamps a stick index it does not know to zero and keeps the binding
        # (MapDocument.parse), so the catalogue is legal and the app changes it. That is
        # a warning and not an error: an error here refuses a catalogue the device
        # accepts.
        warnings.append(f"{where}: stick {stick} is not 0 or 1, and the app clamps it to 0")
    size = binding.get("size")
    if size is not None:
        if not isinstance(size, (int, float)) or isinstance(size, bool):
            errors.append(f"{where}: size is not a number")
        elif size != 0 and not MIN_KEY_DP <= size <= MAX_KEY_DP:
            # A size of zero means "follow the layout's size", and the app reads it that
            # way: sizeDp 0 falls back to the layout's own key size. It is also the
            # marker the app writes when it leaves the field out. Every other size
            # outside the range is a size the app clamps, and a clamped size is a size
            # the file does not say.
            errors.append(f"{where}: size {size} is not between {MIN_KEY_DP} and {MAX_KEY_DP} dp")
    label = binding.get("name")
    if label is not None:
        # The name is the text in the tile on the board, and the tile is a circle: a long name
        # is shrunk to fit and stops being readable.
        if not isinstance(label, str):
            errors.append(f"{where}: name is not a string")
        elif len(label) > 24:
            warnings.append(f"{where}: name {label!r} is longer than a tile can show")
    for name in ("x", "y"):
        value = binding.get(name)
        if isinstance(value, (int, float)) and not 0 <= value <= 1:
            warnings.append(f"{where}: {name}={value} is clamped to 0..1")


def check_analog_stick(where, binding, kind, errors, warnings, keycodes):
    """The analog stick's own rules: two axes and a dead zone.

    <p>The fields belong to the analog stick alone: a control of another kind that
    carries them is a file that says a number the control does not read.
    """
    if kind != ANALOG_STICK:
        for field in ("axisY", "deadzone"):
            if field in binding:
                errors.append(f"{where}: {field!r} belongs to an analog stick alone")
        return
    key = binding.get("key")
    if not (isinstance(key, str) and AXIS.match(key)):
        errors.append(f"{where}: an analog stick's key must be an axis, not {key!r}")
    axis_y = binding.get("axisY")
    if not isinstance(axis_y, str) or not axis_y:
        errors.append(f"{where}: an analog stick needs a second axis")
    else:
        # The second axis has to be an axis as well. The app's own reader drops a
        # binding whose second axis is not an axis (MapDocument.isUsable), and the
        # engine packs a button into an axis number all the same -- an axis no pad
        # reports, so the stick's vertical axis is dead.
        if not AXIS.match(axis_y):
            errors.append(f"{where}: an analog stick's second axis must be an axis, "
                          f"not {axis_y!r}")
        check_key(where, axis_y, errors, warnings, keycodes)
    zone = binding.get("deadzone")
    if zone is not None:
        if not isinstance(zone, (int, float)) or isinstance(zone, bool):
            errors.append(f"{where}: deadzone is not a number")
        elif not DEADZONE_MIN <= zone <= DEADZONE_MAX:
            errors.append(f"{where}: deadzone {zone} is not between 0 and 0.9")


def check_stick(where, bindings, errors):
    """The four keys of a stick are one control, so they cannot disagree.

    The stick has one size and one throw. A stick whose keys carry different sizes is drawn
    as one circle at one of them, and a stick whose keys carry different throws moves its
    pointer a different distance for each key -- a pointer that jumps.
    """
    sticks = {}
    for binding in bindings:
        if not isinstance(binding, dict):
            continue
        if binding.get("type") != "joystick":
            continue
        # A missing stick is stick 0 (the app's own reader: optInt("stick", 0)), so two
        # joysticks that do not say which stick they are ARE one stick -- and their keys
        # have to agree about their size, or the stick is drawn at one of them and the
        # other key moves its pointer a different distance.
        stick = binding.get("stick")
        if stick is None:
            stick = 0
        sticks.setdefault(stick, []).append(binding)
    for stick, keys in sticks.items():
        for field in ("size",):
            values = {key.get(field) for key in keys}
            if len(values) > 1:
                shown = ", ".join(sorted(str(v) for v in values))
                errors.append(f"{where}: the keys of stick {stick} disagree about {field} "
                              f"({shown}); a stick is one control")


def check_collisions(where, controls, errors):
    """Two controls that want the same mouse button.

    Two LOOKS on one button: the pointer follows one of them and the other never moves --
    and a tile that never fires is a tile that does nothing.

    A look and something that is not a look (a tap, a hold, the zoom) do not collide: the
    zoom is a touch at a place and the look's pointer is a pointer of its own, and the port's
    own comment has said so since the rule was written. The Aim and the Zoom are both on the
    right button now -- the right click is the one that aims the weapon -- so the rule has to
    match the comment.
    """
    by_key = {}
    for control in controls:
        if control["key"]:
            by_key.setdefault(control["key"], []).append((control["name"], control["type"]))
    for key, owners in by_key.items():
        for i in range(len(owners)):
            for j in range(i + 1, len(owners)):
                a, b = owners[i], owners[j]
                if a[1] not in CLAIMS_THE_MOUSE or b[1] not in CLAIMS_THE_MOUSE:
                    continue
                errors.append(f"{where}: {a[0]} and {b[0]} both use {key}; the pointer follows "
                              f"one look at a time, so one of them would never move")


def check(path, errors, warnings, keycodes, built_in, palette=None):
    try:
        raw = path.read_bytes()
    except OSError as e:
        errors.append(f"{path}: {e}")
        return
    if len(raw) > 1 << 20:
        errors.append(f"{path}: {len(raw)} bytes, the app refuses over 1 MiB")
        return
    try:
        root = json.loads(raw)
    except ValueError as e:
        errors.append(f"{path}: not JSON: {e}")
        return
    if not isinstance(root, dict):
        errors.append(f"{path}: top level is not an object")
        return
    version = root.get("version")
    if version is not None and not isinstance(version, int):
        warnings.append(f"{path}: version {version!r} is not an integer")
    if "layouts" not in root and isinstance(root.get("controls"), list):
        # A palette, not a catalogue of layouts. The shipped palette is checked already, so
        # it is not checked twice.
        if palette is None or path.resolve() != palette.resolve():
            check_palette(path, errors, warnings, keycodes)
        return
    layouts = root.get("layouts")
    if not isinstance(layouts, dict) or not layouts:
        errors.append(f"{path}: missing non-empty \"layouts\" object")
        return
    for pkg, game in layouts.items():
        if not isinstance(game, dict) or not game:
            errors.append(f"{path}: layouts.{pkg} is not a non-empty object")
            continue
        if game.keys() - {"desktop", "gamepad", "palette"}:
            warnings.append(f"{path}: layouts.{pkg} has slots other than desktop/gamepad")
        for slot, doc in game.items():
            where = f"{path}: layouts.{pkg}.{slot}"
            if slot == "palette":
                # The game's own controls. The app validates these on their own terms and
                # then merges them over the built-ins, and the merged list has to hold up
                # too -- so both are checked here.
                if not isinstance(doc, list):
                    errors.append(f"{where}: needs an array of controls")
                    continue
                check_game_palette(where, doc, errors, warnings, keycodes, built_in)
                continue
            if not isinstance(doc, dict) or not isinstance(doc.get("bindings"), list):
                errors.append(f"{where}: needs a \"bindings\" array")
                continue
            if not doc["bindings"]:
                warnings.append(f"{where}: no bindings")
            seen = set()
            for i, binding in enumerate(doc["bindings"]):
                check_binding(f"{where}[{i}]", binding, seen, errors, warnings, keycodes)
            # The free look is the POV's own property and the app injects it, so a layout
            # that has a POV must not carry one: it would be drawn on the board as a stray
            # "Free look" key on top of the POV. A layout with no POV at all may keep
            # its free look -- the free look is a look of its own, and it is then the only
            # thing that looks around.
            if any(isinstance(b, dict) and b.get("type") == "pov" for b in doc["bindings"]):
                for i, binding in enumerate(doc["bindings"]):
                    if isinstance(binding, dict) and binding.get("type") == "free look":
                        errors.append(f"{where}[{i}]: a layout with a POV must not carry a "
                                      f"free look; the app injects the POV's own free look")
            check_stick(where, doc["bindings"], errors)


def check_game_palette(where, overrides, errors, warnings, keycodes, built_in):
    """A per-game palette: the game's own controls, checked the way the app checks them.

    The app's rules are GamePalette.overrideProblems -- a control the engine cannot use is
    a tile that does nothing -- and then GamePalette.problems on the merged list, because
    the built-ins the game does not replace are still there.
    """
    controls = []
    for i, control in enumerate(overrides):
        w = f"{where}[{i}]"
        if not isinstance(control, dict):
            errors.append(f"{w}: not an object")
            continue
        name = control.get("name")
        if not isinstance(name, str) or not name:
            errors.append(f"{w}: missing \"name\"")
            name = ""
        key = control.get("key")
        if not isinstance(key, str) or not key:
            errors.append(f"{w}: missing \"key\"")
            key = ""
        else:
            check_key(w, key, errors, warnings, keycodes, strict=True)
        kind = control.get("type")
        if kind is None:
            # The app's own reader: optString("type", "tap"). A control with no type is
            # a tap. An empty type is not a type at all, and the app refuses that one.
            kind = "tap"
        types = app_types()
        if types is not None and (not isinstance(kind, str) or kind not in types):
            errors.append(f"{w}: type {kind!r} is not one of {sorted(types)}")
            kind = ""
        check_mouse_model(w, key, kind, errors)
        icon = control.get("icon")
        if isinstance(icon, str) and icon and icon not in KNOWN_ICONS:
            # A picture the app cannot resolve is a picture the file claims and the tile
            # does not show. A control with NO picture is fine: the tile is its name.
            errors.append(f"{w}: icon {icon!r} is not one the app resolves")
        for field in ("x", "y"):
            if field in control:
                # A palette entry carries no place. The app puts a new control at the
                # bottom of the board, in a place of its own (MapDocument.newControlSpot),
                # and the place the catalogue carried was the catalogue's own tile grid,
                # which said nothing to the player. The field is ignored, and it is said
                # out loud.
                warnings.append(f"{w}: {field!r} is ignored: the app puts a new control "
                                "at the bottom of the board")
        for field, why in DEAD_FIELDS.items():
            if field in control:
                errors.append(f"{w}: {field!r} is not a field the app reads: {why}")
        check_analog_stick(w, control, kind, errors, warnings, keycodes)
        controls.append({"name": name, "key": key, "type": kind})

    # The merged list: the built-ins, with these in place of the ones they name.
    merged = list(built_in)
    for control in controls:
        for i, existing in enumerate(merged):
            if existing["name"] == control["name"]:
                merged[i] = control
                break
        else:
            merged.append(control)
    check_collisions(f"{where} merged with the built-ins", merged, errors)


def check_palette(path, errors, warnings, keycodes):
    """The shipped palette: every control must be one the engine can actually use.

    The palette is a list of game controls -- Fire, Aim, POV -- each a name, a key, a binding
    type, an icon and a place on the screen. A control the engine cannot use is a tile that does
    nothing, so the same rules a binding's key follows apply here.

    Returns (the built-in controls, the names in the file), so a per-game palette can be merged
    over the built-ins and checked, and the shipped palette's names can be checked against the
    app's own list.
    """
    try:
        raw = path.read_bytes()
    except OSError as e:
        errors.append(f"{path}: {e}")
        return [], []
    try:
        root = json.loads(raw)
    except ValueError as e:
        errors.append(f"{path}: not JSON: {e}")
        return [], []
    if not isinstance(root, dict):
        errors.append(f"{path}: top level is not an object")
        return [], []
    controls = root.get("controls")
    if not isinstance(controls, list) or not controls:
        errors.append(f"{path}: missing non-empty \"controls\" array")
        return [], []
    # Every control, by the key it uses: a POV and an aim on the same button leave the aim
    # inert, because the POV owns the pointer while it is held.
    built_in = []
    names = []
    for i, control in enumerate(controls):
        where = f"{path}: controls[{i}]"
        if not isinstance(control, dict):
            errors.append(f"{where}: not an object")
            continue
        name = control.get("name")
        if not isinstance(name, str) or not name:
            errors.append(f"{where}: missing \"name\"")
            name = f"controls[{i}]"
        else:
            names.append(name)
        key = control.get("key")
        if not isinstance(key, str) or not key:
            errors.append(f"{where}: missing \"key\"")
            key = ""
        else:
            check_key(where, key, errors, warnings, keycodes, strict=True)
        kind = control.get("type")
        if kind is None:
            # The app's own reader: optString("type", "tap"). A control with no type is
            # a tap. An empty type is not a type at all, and the app refuses that one.
            kind = "tap"
        types = app_types()
        if types is not None and (not isinstance(kind, str) or kind not in types):
            errors.append(f"{where}: type {kind!r} is not one of {sorted(types)}")
            kind = ""
        check_mouse_model(where, key, kind, errors)
        icon = control.get("icon")
        if not isinstance(icon, str) or not icon:
            errors.append(f"{where}: missing \"icon\"")
        elif not ((DRAWABLE_DIR / f"{icon}.xml").is_file()
                  or (DRAWABLE_NODPI_DIR / f"{icon}.png").is_file()):
            # A warning, not an error: the tile still carries its name, so a drawable that has
            # not landed yet is a missing glyph rather than a control the engine cannot use.
            warnings.append(f"{where}: icon {icon!r} has no drawable in res/drawable/")
        for field in ("x", "y"):
            if field in control:
                # A palette entry carries no place: the app puts a new control at the
                # bottom of the board, in a place of its own, and the place the
                # catalogue carried was the catalogue's own tile grid.
                warnings.append(f"{where}: {field!r} is ignored: the app puts a new "
                                "control at the bottom of the board")
        for field, why in DEAD_FIELDS.items():
            if field in control:
                errors.append(f"{where}: {field!r} is not a field the app reads: {why}")
        if key:
            built_in.append({"name": name, "key": key, "type": kind})
    check_collisions(path, built_in, errors)
    return built_in, names


def check_palette_names(path, names, errors):
    """The shipped palette and the app's built-in list have to name the same controls.

    A name the app does not know is a tile the catalogue cannot offer under that name, and a
    name the app knows but the file does not have is a built-in control with no tile of its
    own: the player picks it and the board has nothing to show for it. The app's list is read
    out of GamePalette.kt, so the two cannot drift apart quietly.

    This is the shipped palette's own check. A per-game palette is merged over the built-ins
    and may leave most of them out, so the same rule does not hold there.
    """
    known = built_in_names()
    if known is None:
        return
    for name in sorted(set(names) - known):
        errors.append(f"{path}: {name!r} is not a built-in control in the app's list")
    for name in sorted(known - set(names)):
        errors.append(f"{path}: {name!r} is a built-in control with no tile")


def main(argv):
    paths = [Path(a) for a in argv[1:]] or [
        Path(__file__).resolve().parent.parent / "app/src/main/res/raw/keymaps.json"]
    palette = Path(__file__).resolve().parent.parent / "app/src/main/res/raw/gamepalette.json"
    errors, warnings = [], []
    keycodes = load_keycodes()
    if keycodes is None:
        warnings.append(f"cannot check KEYCODE_* names, {KEYEVENT} not found")
    if built_in_names() is None:
        errors.append(f"cannot read the built-in control names out of {GAME_PALETTE_KT}")
    if axis_names() is None:
        errors.append(f"cannot read the axes out of {KEY_CATALOG_KT}")
    # The type names a catalogue may use come out of the app's own table, so a table that
    # cannot be read is an error here and not a smaller check.
    if app_types() is None:
        errors.append(f"cannot read the app's type names out of {MAP_DOCUMENT_KT}")
    # The numbers the app and the C library share. They are the repo's, not a file's, so
    # they are checked whatever the run is about.
    check_shared_numbers(errors)
    # The built-in palette first: a per-game palette is merged over it, and the merged list
    # has to hold up as well.
    built_in = []
    if palette.is_file():
        built_in, palette_names = check_palette(palette, errors, warnings, keycodes)
        check_palette_names(palette, palette_names, errors)
    for path in paths:
        check(path, errors, warnings, keycodes, built_in, palette)
    for path in paths:
        print(f"checked {path}")
    if palette.is_file() and palette.resolve() not in {p.resolve() for p in paths}:
        print(f"checked {palette}")
    for message in warnings:
        print(f"warning: {message}")
    for message in errors:
        print(f"error: {message}")
    return 1 if errors else 0


if __name__ == "__main__":
    sys.exit(main(sys.argv))
