#!/usr/bin/env python3
"""Panda Mouse Pro keymap -> AOPC keymapper layout.

Panda keeps a per-game keymap in its own app data as JSON (the file
"keymap_cloud_config_json"), and every control in it is a "type" (the
decompiled name is "direction") with a key code, a place on the screen and
a radius. This reads that file and writes the layout the AOPC key mapper
reads: the same places, the same keys, and the control kinds the port's
engine already implements.

The two are not the same model, so the conversion is a mapping and not a
copy, and the differences are worth naming:

* Panda's mouse buttons are its own numbers (311..317). Ours are the
  engine's pseudo keys (-8..-1), so 311 becomes MOUSE_LEFT and so on.
* Panda's compass arms (types 1..4) are four keys around one point, and
  they are a joystick here: one control, four directions, one pointer.
* Panda's sight (type 10) is the mouse's own look, and it is the port's
  POV here: the touch the mouse moves, the key MOUSE_MOVE and the port's
  own anchor. Panda's own key on the sight is its *secondary* key, and
  the port has no counterpart for it.
* Panda's fire (type 9) is the port's shoot, and its zoom keys (36/37)
  are the port's zoom.
* The port's own sizes are used for the kinds the port knows: the
  movement control is drawn at 192 dp, the fire at 144, the look at 128,
  the zoom at 112 and a plain key at 100. Panda's radius is a fraction
  of the screen's long edge and every plain control in a keymap shares
  it, so it carries nothing the port's own sizes do not say better.
* The mouse's middle button is the port's look lock, and the app injects
  it, so a keymap that binds it is left alone.
* The desktop's own keys are not bound: the mapper eats a key it has a
  binding for, and ESC, TAB and CAPS_LOCK belong to the desktop.
* The gyro, the macro language, the crosshair, the visual angle, the
  cursor and the game's own recoil pattern have no counterpart here, and
  they are reported rather than dropped silently.

usage:
    panda-keymap.py --input panda.json --pkg com.example.game --out layout.json
    panda-keymap.py --input panda.json --list-modes

SPDX-License-Identifier: Apache-2.0
"""

import argparse
import json
import sys

# The port's pseudo keys: the engine's own numbers for the mouse.
PSEUDO = {
    311: "MOUSE_LEFT",
    312: "MOUSE_RIGHT",
    313: "MOUSE_MIDDLE",
    314: "MOUSE_FORWARD",
    315: "MOUSE_BACK",
    316: "WHEEL_UP",
    317: "WHEEL_DOWN",
}

# The keycodes a game profile actually uses, by the platform's own names.
# The platform owns these names (KeyEvent.keyCodeToString) and the port's
# catalogue is built from them, so a name here is one the app can parse.
KEYCODES = {
    **{c: "KEYCODE_" + chr(ord("A") + i) for i, c in enumerate(range(29, 55))},
    7: "KEYCODE_0", 8: "KEYCODE_1", 9: "KEYCODE_2", 10: "KEYCODE_3",
    11: "KEYCODE_4", 12: "KEYCODE_5", 13: "KEYCODE_6", 14: "KEYCODE_7",
    15: "KEYCODE_8", 16: "KEYCODE_9",
    57: "KEYCODE_ALT_LEFT", 58: "KEYCODE_ALT_RIGHT",
    59: "KEYCODE_SHIFT_LEFT", 60: "KEYCODE_SHIFT_RIGHT",
    61: "KEYCODE_TAB", 62: "KEYCODE_SPACE", 66: "KEYCODE_ENTER",
    67: "KEYCODE_DEL", 68: "KEYCODE_GRAVE", 69: "KEYCODE_MINUS",
    70: "KEYCODE_EQUALS", 71: "KEYCODE_LEFT_BRACKET",
    72: "KEYCODE_RIGHT_BRACKET", 73: "KEYCODE_BACKSLASH",
    74: "KEYCODE_SEMICOLON", 75: "KEYCODE_APOSTROPHE", 76: "KEYCODE_SLASH",
    77: "KEYCODE_AT", 111: "KEYCODE_ESCAPE", 113: "KEYCODE_CTRL_LEFT",
    114: "KEYCODE_CTRL_RIGHT", 115: "KEYCODE_CAPS_LOCK",
    117: "KEYCODE_META_LEFT", 118: "KEYCODE_META_RIGHT",
    **{131 + i: "KEYCODE_F" + str(i + 1) for i in range(12)},
}

# Panda's type (its "direction") -> the port's control kind.
#
# The arms are the joystick: one control, four directions, one pointer, and
# the four keys share the point and the radius they were drawn at.
ARMS = {1: (-1.0, 0.0), 2: (0.0, -1.0), 3: (1.0, 0.0), 4: (0.0, 1.0)}

KINDS = {
    0: "tap",        # a plain key
    9: "shoot",      # the fire
    10: "pov",       # the sight: the mouse's own look
    31: "tap",       # the backpack
    32: "multiply",  # the multi-tap
    33: "swipe",     # the swipe
    34: "order",     # the ordered sequence
    36: "zoom",      # the zoom in
    37: "zoom",      # the zoom out
    40: "tap",       # get out of the vehicle
}

# The mouse's own buttons, by the key and not only by Panda's type.
#
# The port's own conventions are these: the left button is the fire, the right button
# taps a control on the screen (the zoom) and the middle button is the look lock,
# which the app injects. A keymap that binds the right button as a plain key would
# take the port's zoom away and put a tap in its place, so the key decides here.
BY_KEY = {
    "MOUSE_LEFT": "shoot",
    "MOUSE_RIGHT": "zoom",
}

# What the port has no counterpart for, and what is said about it.
NO_EQUIVALENT = {
    5: "the crosshair (the port's crosshair is its own)",
    8: "the mouse's own picture (the port's cursor is the desktop's)",
    11: "the cursor position (the virtual cursor's anchor)",
    12: "the gyroscope (this PC has no gyro)",
    28: "the macro language (not taken; see plan/09-panda-pro-features.md)",
    30: "the visual angle overlay",
    35: "the half-fire (recoil) key",
    49: "the drop",
    50: "the radial menu",
}

# The keys the desktop owns. The mapper eats a key it has a binding for, so
# binding these would take them away from the desktop while the game is in
# front -- and a player who cannot leave the game with ESC is a player who
# cannot play.
DESKTOP_KEYS = {
    "KEYCODE_ESCAPE": "the desktop's own cancel",
    "KEYCODE_TAB": "the desktop's own focus",
    "KEYCODE_CAPS_LOCK": "the desktop's own caps lock",
}

# The port's own sizes, in dp, for the kinds it knows. The key size the
# layout carries is the size every key without one of its own is drawn at,
# and a kind the port knows has a size of its own.
SIZES = {
    "joystick": 192,
    "shoot": 144,
    "pov": 128,
    "zoom": 112,
}

# The port's own anchor for the look. Panda's sight is the mouse's aim
# point on the phone's screen, and the phone's top of screen is not where a
# desktop's look starts, so the port's own anchor is used.
LOOK_X = 0.62
LOOK_Y = 0.62

# The key the port's look is on: the mouse's own movement. Panda's sight carries a
# key of its own -- its *secondary* key -- and that is not what the look is.
LOOK_KEY = "MOUSE_MOVE"

# The tap's length, in ms, and the floor the engine has: anything below it
# is raised, so a number under it is a number the engine ignores.
TAP_MS_MIN = 16
TAP_MS_MAX = 500
TAP_MS_DEFAULT = 40
# Panda's own default press, in milliseconds: the daemon's fallback when the
# keymap says nothing (GameEventConvert, the daemon's own code).
TAP_MS_PANDA = 50

# The multi-tap's own bounds: how many taps it may contain, and the gap between
# them. They are the port's own (MapDocument's MULTIPLY_COUNT_* and the
# interval's limits).
MULTIPLY_COUNT_MIN = 2
MULTIPLY_COUNT_MAX = 50
MULTIPLY_GAP_MIN = 40
MULTIPLY_GAP_MAX = 500

# Panda's third number is not a multiplier: it is the system's pointer
# speed, an offset from -10 to +5, and Panda converts it before it sends
# it, with its own curve -- 2^(offset/4). The port's own model has the
# same curve (aopc_panda_system_multiplier in the key mapper's C library).
PANDA_SYSTEM_MIN = -10.0
PANDA_SYSTEM_MAX = 5.0


def key_name(code):
    """The port's name for a key code, or None when it is not a key."""
    if code in PSEUDO:
        return PSEUDO[code]
    return KEYCODES.get(code)


def panda_multiplier(offset):
    """Panda's pointer-speed offset as the multiplier it means."""
    if offset is None:
        return 1.0
    value = float(offset)
    if value < PANDA_SYSTEM_MIN:
        value = PANDA_SYSTEM_MIN
    elif value > PANDA_SYSTEM_MAX:
        value = PANDA_SYSTEM_MAX
    return 2.0 ** (value / 4.0)


def size_for(kind):
    """The control's size in dp, from the kind the port knows."""
    return SIZES.get(kind, 100)


def convert(config, pkg, mode, notes):
    """The layout for one Panda config, as the port's layout JSON."""
    modes = config.get("modeList") or []
    if mode is None:
        mode = config.get("currentMode") or (modes[0].get("mode") if modes else 1)
    chosen = None
    for m in modes:
        if m.get("mode") == mode:
            chosen = m
            break
    if chosen is None:
        if not modes:
            raise SystemExit("the config has no mode list")
        chosen = modes[0]
        notes.append("mode %s is not in the config; mode %s was used" %
                     (mode, chosen.get("mode")))

    # The mode's own sensitivity: Panda's numbers are the system's pointer
    # speed, and the port's are multipliers, so they are converted.
    sens_x = panda_multiplier(chosen.get("sensitivity"))
    sens_y = panda_multiplier(chosen.get("sensitivityY"))
    sens_system = panda_multiplier(chosen.get("sensitivitySystem"))
    if (sens_x, sens_y, sens_system) != (1.0, 1.0, 1.0):
        notes.append(
            "the mode's sensitivity %s/%s/%s (Panda's pointer speed) is the "
            "multiplier %s/%s/%s" % (
                chosen.get("sensitivity"), chosen.get("sensitivityY"),
                chosen.get("sensitivitySystem"),
                round(sens_x, 3), round(sens_y, 3), round(sens_system, 3)))

    bindings = []
    control = 0
    stick_control = {}
    look_written = False
    for key in chosen.get("keyList") or []:
        kind_id = key.get("type")
        if kind_id in NO_EQUIVALENT:
            notes.append("skipped: %s" % NO_EQUIVALENT[kind_id])
            continue
        if kind_id in ARMS:
            kind = "joystick"
        elif kind_id == 34:
            # The port's order is a sequence of points, and the points are the
            # player's own; a keymap that carries none would play two taps in the
            # middle of the screen.
            notes.append("skipped: the ordered sequence (the port's order plays "
                         "points, and the keymap carries none)")
            continue
        elif kind_id in KINDS:
            kind = KINDS[kind_id]
        else:
            notes.append("skipped: the type %s is not one this port has" % kind_id)
            continue

        code = key.get("keyCode") or 0
        name = key_name(code)
        if name is None:
            notes.append("skipped: the key code %s is not one this port has" % code)
            continue
        if name in DESKTOP_KEYS:
            notes.append("skipped: %s is %s" % (name, DESKTOP_KEYS[name]))
            continue
        if name == "MOUSE_MIDDLE":
            notes.append("skipped: the middle mouse button is the port's look lock, "
                         "and the app injects it")
            continue
        if name in BY_KEY:
            kind = BY_KEY[name]

        modifier = ""
        mod_code = key.get("modifier") or 0
        if mod_code:
            modifier = key_name(mod_code) or ""
            if not modifier:
                notes.append("the modifier %s was dropped" % mod_code)

        places = key.get("keyPosList") or []
        if not places:
            notes.append("skipped: %s has no place on the screen" % name)
            continue

        if kind == "pov":
            # The sight is the mouse's own look: the port's POV is the same
            # thing, and it is keyed by the mouse's movement and anchored
            # where the port anchors it.
            if look_written:
                notes.append("skipped: the second sight (the port has one look)")
                continue
            look_written = True
            binding = {
                "key": LOOK_KEY,
                "type": "pov",
                "x": LOOK_X,
                "y": LOOK_Y,
                "size": size_for("pov"),
            }
            if sens_x != 1.0:
                binding["sensitivity"] = round(sens_x, 4)
            if sens_y != 1.0:
                binding["sensitivityY"] = round(sens_y, 4)
            if sens_system != 1.0:
                binding["sensSystem"] = round(sens_system, 4)
            if key.get("keyCode"):
                notes.append("the sight's own key (%s) is its secondary key, and "
                             "the port has no counterpart for it" %
                             (key.get("keyName") or key.get("keyCode")))
            bindings.append(binding)
            control += 1
            binding["control"] = control
            continue

        for place in places:
            binding = {
                "key": name,
                "type": kind,
                "x": round(float(place.get("x", 0.5)), 6),
                "y": round(float(place.get("y", 0.5)), 6),
                "size": size_for(kind),
            }
            if modifier:
                binding["modifier"] = modifier
            if kind == "multiply":
                # The count is the low byte of the behaviour bits, and the gap
                # between the taps is the control's own argument.
                count = (key.get("operate") or 0) & 255
                if count < MULTIPLY_COUNT_MIN:
                    count = MULTIPLY_COUNT_MIN
                elif count > MULTIPLY_COUNT_MAX:
                    count = MULTIPLY_COUNT_MAX
                binding["count"] = count
                gap = int(key.get("args") or 0)
                if gap and (gap < MULTIPLY_GAP_MIN or gap > MULTIPLY_GAP_MAX):
                    notes.append("the multi-tap's gap is %s ms, which is outside the "
                                 "port's own %s..%s ms; it was brought inside it"
                                 % (gap, MULTIPLY_GAP_MIN, MULTIPLY_GAP_MAX))
                    gap = MULTIPLY_GAP_MIN if gap < MULTIPLY_GAP_MIN else MULTIPLY_GAP_MAX
                if gap:
                    binding["ms"] = gap
            if kind == "tap":
                # Panda's plain key has three press behaviours, and they are bits
                # of its own: a tap (bit 2), a long press (bit 4) and a hold, which
                # is what a keymap without either bit does. The press's length is
                # read in the tap behaviour alone -- the hold keeps the finger down
                # until the key comes up, and the length is not looked at. The
                # port's own convention is a tap for a button, so the tap is what
                # comes out, and the length is carried where Panda reads it.
                total = key.get("totalTime") or 0
                if (key.get("operate") or 0) & 2:
                    ms = int(total) if total else TAP_MS_PANDA
                    if ms < TAP_MS_MIN:
                        notes.append("the press of %s is %s ms, which is under the "
                                     "port's own floor of %s ms; it was raised to it"
                                     % (name, ms, TAP_MS_MIN))
                        ms = TAP_MS_MIN
                    elif ms > TAP_MS_MAX:
                        ms = TAP_MS_MAX
                    if ms != TAP_MS_DEFAULT:
                        binding["ms"] = ms
                elif total:
                    notes.append("the press of %s is %s ms, and Panda's own keymap "
                                 "holds the touch until the key comes up, so the "
                                 "length is not read there either" % (name, total))
            if kind == "joystick":
                # The compass's four arms are one stick, and it is the first stick
                # there is: the arms are the only thing that makes a joystick here.
                stick = 0
                binding["stick"] = stick
                if stick not in stick_control:
                    control += 1
                    stick_control[stick] = control
                binding["control"] = stick_control[stick]
                dx, dy = ARMS[kind_id]
                binding["dx"] = dx
                binding["dy"] = dy
            else:
                control += 1
                binding["control"] = control
            bindings.append(binding)

    layout = {"bindings": bindings, "keySize": 100, "format": 2}
    return layout


def list_modes(config):
    """The modes a config carries, with what each of them holds."""
    for mode in config.get("modeList") or []:
        keys = mode.get("keyList") or []
        kinds = {}
        for key in keys:
            kind = key.get("type")
            kinds[kind] = kinds.get(kind, 0) + 1
        print("mode %-4s %-14s type %-4s keys %-4d sensitivity %s/%s/%s" % (
            mode.get("mode"), repr(mode.get("modeName") or ""), mode.get("modeType"),
            len(keys), mode.get("sensitivity"), mode.get("sensitivityY"),
            mode.get("sensitivitySystem")))
        print("        types: %s" % ", ".join(
            "%s:%s" % (k, v) for k, v in sorted(kinds.items())))


def main():
    ap = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    ap.add_argument("--input", required=True, help="Panda's keymap JSON")
    ap.add_argument("--pkg", help="the package to convert (the one with no name: the only one)")
    ap.add_argument("--mode", type=int, help="the mode to convert (default: the current one)")
    ap.add_argument("--list-modes", action="store_true",
                    help="print the modes the file carries and stop")
    ap.add_argument("--out", help="where to write the layout (default: stdout)")
    args = ap.parse_args()

    with open(args.input, "r", encoding="utf-8") as handle:
        configs = json.load(handle)
    if isinstance(configs, dict):
        configs = configs.get("keymaps", [configs])

    notes = []
    chosen = None
    for config in configs:
        if isinstance(config, dict) and "config" in config:
            config = config["config"]
        if args.pkg and config.get("pkgName") != args.pkg:
            continue
        chosen = config
        break
    if chosen is None:
        raise SystemExit("no config for %s in that file" % (args.pkg or "the first one"))

    if args.list_modes:
        list_modes(chosen)
        return

    layout = convert(chosen, args.pkg, args.mode, notes)
    text = json.dumps(layout, indent=1, sort_keys=False)
    if args.out:
        with open(args.out, "w", encoding="utf-8") as handle:
            handle.write(text + "\n")
    else:
        print(text)
    for note in notes:
        print("note: %s" % note, file=sys.stderr)
    print("converted %s: %d bindings" % (chosen.get("pkgName"), len(layout["bindings"])),
          file=sys.stderr)


if __name__ == "__main__":
    main()
