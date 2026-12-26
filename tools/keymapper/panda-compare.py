#!/usr/bin/env python3
"""Panda Mouse Pro's keymaps beside the port's own catalogue, control by control.

The two catalogues are not the same model, so the comparison is not a diff of two
files: Panda's control is a "type" with a key code, a place on the screen and a
radius, and the port's control is a type with a key, a place and a size in dp.
What can be compared is the *inventory* -- which actions a game offers, and which
key each of them is on -- and the places, once both are in fractions of the screen.

This reads both and prints the difference, per package and per mode:

  * the controls the port has that Panda's keymap does not,
  * the controls Panda's keymap has that the port does not,
  * the controls both have, with the two places side by side,
  * and the fields of Panda's model that the port's model has no counterpart for,
    which is the list of what the port cannot express yet.

Panda's file is one of:

  * the extraction's `predefined-keymaps.json` -- a list of the published
    keymaps, or an object with a `keymaps` list in it,
  * the app's own `keymap_local_config_json.raw` -- a one-element list,
  * a single keymap.

usage:
    panda-compare.py --panda /path/to/predefined-keymaps.json
    panda-compare.py --panda ... --pkg com.activision.callofduty.shooter
    panda-compare.py --panda ... --json

SPDX-License-Identifier: Apache-2.0
"""

import argparse
import importlib.util
import json
import os
import sys

HERE = os.path.dirname(os.path.abspath(__file__))

# The importer holds the one table of Panda's key codes and the port's names for
# them, so the two tools cannot drift apart: the comparison reads the names out of
# the converter it is comparing against.
def _load_converter():
    path = os.path.join(HERE, "panda-keymap.py")
    spec = importlib.util.spec_from_file_location("panda_keymap", path)
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


CONV = _load_converter()

# The port's own catalogue, unless another one is named.
DEFAULT_OURS = os.path.join(
    HERE, "..", "..", "aopc-keymapper", "app", "src", "main", "res", "raw", "keymaps.json"
)

# Panda's type -> the port's type, read out of the converter itself.
#
# The converter is what decides what a Panda control becomes, so the comparison
# reads that decision instead of keeping a copy of it: a copy is a second table
# that drifts, and it had already drifted (the sight was called an aim here and
# is the port's POV there).
def _port_types():
    out = {}
    for code in CONV.ARMS:
        out[code] = "joystick"
    out.update(CONV.KINDS)
    return out


PANDATYPE = _port_types()

# Panda's sight: the mouse's own look, which is the port's POV. Its own key on the
# sight is Panda's *secondary* key, so the two catalogues are compared on the
# port's look and not on that key.
SIGHT = 10

# The fields of Panda's control that the port's control has no counterpart for.
# Each one is a thing Panda can do that the port cannot, and each is worth
# saying out loud rather than dropping silently.
NO_COUNTERPART = {
    "operate": "the control's own behaviour bits (the fire's recoil key, the compass's run key)",
    "totalTime": "how long the control is held",
    "args": "the control's own argument",
    "args2": "the control's second argument",
    "args3": "the control's third argument",
    "commands": "the macro steps",
    "path": "the swipe path",
    "specialClass": "the view class that reacts to the control",
    "sightArea": "the rectangle the sight may move in",
    "modeType": "the mode's own kind (touch or key)",
}


def load_panda(path):
    """The keymaps in a Panda file, as a list of configs."""
    with open(path, "r", encoding="utf-8") as handle:
        data = json.load(handle)
    if isinstance(data, dict):
        data = data.get("keymaps", [])
    out = []
    for entry in data:
        config = entry.get("config", entry) if isinstance(entry, dict) else entry
        if isinstance(config, dict) and config.get("modeList") is not None:
            out.append(config)
    return out


def load_ours(path):
    """The port's catalogue: a package -> a slot -> a list of controls."""
    with open(path, "r", encoding="utf-8") as handle:
        data = json.load(handle)
    layouts = data.get("layouts", {})
    out = {}
    for pkg, slots in layouts.items():
        controls = {}
        for slot, layout in slots.items():
            if slot == "palette":
                continue
            bindings = (layout or {}).get("bindings") or []
            controls[slot] = bindings
        out[pkg] = controls
    return out


def panda_controls(mode):
    """Panda's controls of one mode, as a list of dicts with the port's names."""
    out = []
    for key in mode.get("keyList") or []:
        code = key.get("keyCode") or 0
        kind_id = key.get("type")
        if kind_id == SIGHT:
            # The sight is the mouse's own look, and the port's look is the POV on the
            # mouse's movement. Panda's own key on the sight is its secondary key, so
            # comparing on that key would put the port's POV on one side and Panda's
            # sight on the other -- the same control, counted twice.
            name = CONV.LOOK_KEY
            kind = "pov"
        else:
            name = CONV.key_name(code)
            kind = PANDATYPE.get(kind_id)
            if kind is None:
                # A type the port has no counterpart for: the converter says what it
                # is, so the report says that instead of a number.
                said = CONV.NO_EQUIVALENT.get(kind_id)
                kind = said.split(" (")[0] if said else "type %s" % kind_id
        places = key.get("keyPosList") or []
        out.append({
            "key": name,
            "panda_key": (key.get("keyName") or "").strip(),
            "type": kind,
            "panda_type": kind_id,
            "x": places[0].get("x") if places else None,
            "y": places[0].get("y") if places else None,
            "radius": key.get("radiusRatio") or 0.0,
            "raw": key,
        })
    return out


def our_controls(bindings):
    """The port's controls of one layout, as a list of dicts."""
    out = []
    for binding in bindings:
        out.append({
            "key": binding.get("key"),
            "name": binding.get("name") or "",
            "type": binding.get("type") or "tap",
            "x": binding.get("x"),
            "y": binding.get("y"),
            "size": binding.get("size"),
        })
    return out


def compare(pkg, config, ours):
    """The comparison of one package, as a dict."""
    result = {
        "pkg": pkg,
        "panda_version": config.get("version"),
        "modes": [],
    }
    our_slots = ours.get(pkg, {})
    # A package the port has no layout for is compared against nothing, and the
    # comparison is then everything Panda has. Saying so is the point of the tool:
    # an empty slot would read as "nothing to say" about the one game where the
    # most is to say.
    slot_names = sorted(our_slots) if our_slots else [None]
    for mode in config.get("modeList") or []:
        panda = panda_controls(mode)
        entry = {
            "mode": mode.get("mode"),
            "mode_name": mode.get("modeName") or "",
            "mode_type": mode.get("modeType"),
            "sensitivity": [mode.get("sensitivity"), mode.get("sensitivityY"),
                             mode.get("sensitivitySystem")],
            "sight_area": mode.get("sightArea"),
            "slots": [],
        }
        for slot in slot_names:
            mine = our_controls(our_slots.get(slot) or [])
            panda_keys = {}
            for control in panda:
                panda_keys.setdefault(control["key"], []).append(control)
            our_keys = {}
            for control in mine:
                our_keys.setdefault(control["key"], []).append(control)
            only_ours = [c for k, v in our_keys.items() if k not in panda_keys for c in v]
            only_panda = [c for k, v in panda_keys.items() if k not in our_keys for c in v]
            both = []
            for key in sorted(set(our_keys) & set(panda_keys)):
                for mine_c, panda_c in zip(our_keys[key], panda_keys[key]):
                    both.append({"ours": mine_c, "panda": panda_c})
            entry["slots"].append({
                "slot": slot or "(we have no layout)",
                "ours_count": len(mine),
                "panda_count": len(panda),
                "only_ours": only_ours,
                "only_panda": only_panda,
                "both": both,
            })
        result["modes"].append(entry)
    return result


def panda_only_fields(config):
    """The fields of Panda's model that this keymap uses and the port has no counterpart for."""
    used = {}
    for mode in config.get("modeList") or []:
        for key in mode.get("keyList") or []:
            for field in NO_COUNTERPART:
                if field in ("sightArea", "modeType"):
                    continue
                value = key.get(field)
                if value not in (None, 0, "", [], {}):
                    used.setdefault(field, []).append(
                        "%s (%s)" % (key.get("keyName") or "?", key.get("type")))
        if mode.get("sightArea") and any(mode["sightArea"].values()):
            used.setdefault("sightArea", []).append("mode %s" % mode.get("mode"))
    for mode in config.get("modeList") or []:
        if mode.get("modeType") not in (None, 0):
            used.setdefault("modeType", []).append("mode %s" % mode.get("mode"))
    return used


def print_report(results, ours_path, panda_path):
    print("Panda Mouse Pro's keymaps beside the port's own catalogue")
    print("")
    print("  panda  %s" % panda_path)
    print("  ours   %s" % ours_path)
    print("")
    for result in results:
        print("=" * 78)
        print("%s   (Panda's keymap version %s)" % (result["pkg"], result["panda_version"]))
        if not result["modes"]:
            print("  no modes")
            continue
        for mode in result["modes"]:
            print("")
            print("  mode %s %s   (modeType %s, sensitivity %s)" % (
                mode["mode"], repr(mode["mode_name"]), mode["mode_type"],
                "/".join(str(s) for s in mode["sensitivity"])))
            for slot in mode["slots"]:
                print("")
                print("    our slot %-22s %2d controls      Panda: %2d controls" % (
                    slot["slot"], slot["ours_count"], slot["panda_count"]))
                if slot["only_ours"]:
                    print("      we have and Panda does not:")
                    for control in slot["only_ours"]:
                        print("        %-22s %-10s %-10s at %.3f %.3f%s" % (
                            control["key"], control["type"], control["name"],
                            control["x"] or 0.0, control["y"] or 0.0,
                            "" if not control["size"] else "  %s dp" % control["size"]))
                if slot["only_panda"]:
                    print("      Panda has and we do not:")
                    for control in slot["only_panda"]:
                        print("        %-22s %-10s %-10s at %.3f %.3f  r=%.4f" % (
                            control["key"], control["type"], control["panda_key"],
                            control["x"] or 0.0, control["y"] or 0.0, control["radius"]))
                if slot["both"]:
                    print("      in both (our place | Panda's place):")
                    for pair in slot["both"]:
                        ours_c, panda_c = pair["ours"], pair["panda"]
                        print("        %-22s %-10s %.3f %.3f | %.3f %.3f" % (
                            ours_c["key"], ours_c["type"],
                            ours_c["x"] or 0.0, ours_c["y"] or 0.0,
                            panda_c["x"] or 0.0, panda_c["y"] or 0.0))
    print("")
    print("=" * 78)
    print("Panda's fields that this keymap uses and the port's model has no counterpart for")
    for result in results:
        config = result["_config"]
        used = panda_only_fields(config)
        if not used:
            continue
        print("")
        print("  %s" % result["pkg"])
        for field in sorted(used):
            values = used[field]
            print("    %-12s %s" % (field, NO_COUNTERPART.get(field, "")))
            print("        %d control(s): %s%s" % (
                len(values), ", ".join(values[:6]),
                ", ..." if len(values) > 6 else ""))


def main():
    ap = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    ap.add_argument("--panda", required=True, help="Panda's keymap file")
    ap.add_argument("--ours", default=DEFAULT_OURS, help="the port's catalogue")
    ap.add_argument("--pkg", help="only this package")
    ap.add_argument("--json", action="store_true", help="print the comparison as JSON")
    args = ap.parse_args()

    configs = load_panda(args.panda)
    if args.pkg:
        configs = [c for c in configs if c.get("pkgName") == args.pkg]
        if not configs:
            raise SystemExit("no keymap for %s in that file" % args.pkg)
    ours = load_ours(args.ours)

    results = []
    for config in configs:
        pkg = config.get("pkgName")
        result = compare(pkg, config, ours)
        result["_config"] = config
        results.append(result)

    if args.json:
        for result in results:
            result.pop("_config", None)
        print(json.dumps(results, indent=1, sort_keys=True))
        return

    print_report(results, args.ours, args.panda)


if __name__ == "__main__":
    main()
