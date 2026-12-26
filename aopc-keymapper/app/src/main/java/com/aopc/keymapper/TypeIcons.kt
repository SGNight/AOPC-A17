/*
 * Copyright (C) 2026 The Android Open-Portable Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package com.aopc.keymapper

/**
 * The icon that shows what kind of control a binding type is.
 *
 * <p>The engine reads the type as a number, so the type alone says nothing to the player: a list
 * of "pov", "shoot" and "lock" reads like three words. An icon says it at a glance.
 *
 * <p>The icons are **Panda Mouse Pro's own**, copied out of that app's decompiled resources
 * (see {@code docs/games-debugging/}): the port's mapper is the same idea as Panda's, and the
 * art that says "fire" or "joystick" at a glance already exists and is measured on this port.
 * They live under {@code res/drawable-nodpi/pmp_*} and are drawn in the app's own colour, so
 * they read as the app's icons and not as a screenshot of another app.
 *
 * <p>The key icons are Panda's <b>stock keymapper icons</b>, copied out of its APK as vectors
 * ({@code pmp_keymap_icon_*}): the forty-seven ids of its keymapper table, plus its own free
 * look. Its table holds one entry more -- the accelerate constant -- and the port does not carry
 * that one. A player picks a control by the picture: the fire looks like a fire and the reload
 * looks like a magazine, and the word under it is only there for the search.
 *
 * <p>The icons live here rather than in {@link MapDocument} because they are resources: the
 * document model is compiled into the test APK, which carries no resources of its own.
 */
internal class TypeIcons private constructor() {

    companion object {

        /**
         * Panda Mouse Pro's stock keymapper icons, by name.
         *
         * <p>The names are the drawable names, so the palette's JSON carries the icon and the
         * lookup is one map read. The table is written out rather than looked up by name at run
         * time: a reflection lookup would be slower and would fail quietly, and a missing icon
         * has to be a compile error here rather than an empty box on the board.
         */
        private val PANDA_ICONS = HashMap<String, Int>()

        init {
            PANDA_ICONS["pmp_keymap_icon_aim"] = R.drawable.pmp_keymap_icon_aim
            PANDA_ICONS["pmp_keymap_icon_attack"] = R.drawable.pmp_keymap_icon_attack
            PANDA_ICONS["pmp_keymap_icon_bag"] = R.drawable.pmp_keymap_icon_bag
            PANDA_ICONS["pmp_keymap_icon_brake"] = R.drawable.pmp_keymap_icon_brake
            PANDA_ICONS["pmp_keymap_icon_cancel"] = R.drawable.pmp_keymap_icon_cancel
            PANDA_ICONS["pmp_keymap_icon_combo"] = R.drawable.pmp_keymap_icon_combo
            PANDA_ICONS["pmp_keymap_icon_confirm"] = R.drawable.pmp_keymap_icon_confirm
            PANDA_ICONS["pmp_keymap_icon_crouch"] = R.drawable.pmp_keymap_icon_crouch
            PANDA_ICONS["pmp_keymap_icon_drag"] = R.drawable.pmp_keymap_icon_drag
            PANDA_ICONS["pmp_keymap_icon_drift"] = R.drawable.pmp_keymap_icon_drift
            PANDA_ICONS["pmp_keymap_icon_fire"] = R.drawable.pmp_keymap_icon_fire
            PANDA_ICONS["pmp_keymap_icon_freelook_default"] = R.drawable.pmp_keymap_icon_freelook_default
            PANDA_ICONS["pmp_keymap_icon_grenade"] = R.drawable.pmp_keymap_icon_grenade
            PANDA_ICONS["pmp_keymap_icon_heal"] = R.drawable.pmp_keymap_icon_heal
            PANDA_ICONS["pmp_keymap_icon_interact"] = R.drawable.pmp_keymap_icon_interact
            PANDA_ICONS["pmp_keymap_icon_item"] = R.drawable.pmp_keymap_icon_item
            PANDA_ICONS["pmp_keymap_icon_jump"] = R.drawable.pmp_keymap_icon_jump
            PANDA_ICONS["pmp_keymap_icon_map"] = R.drawable.pmp_keymap_icon_map
            PANDA_ICONS["pmp_keymap_icon_mark"] = R.drawable.pmp_keymap_icon_mark
            PANDA_ICONS["pmp_keymap_icon_nitro"] = R.drawable.pmp_keymap_icon_nitro
            PANDA_ICONS["pmp_keymap_icon_pass"] = R.drawable.pmp_keymap_icon_pass
            PANDA_ICONS["pmp_keymap_icon_pause"] = R.drawable.pmp_keymap_icon_pause
            PANDA_ICONS["pmp_keymap_icon_peek"] = R.drawable.pmp_keymap_icon_peek
            PANDA_ICONS["pmp_keymap_icon_pickup"] = R.drawable.pmp_keymap_icon_pickup
            PANDA_ICONS["pmp_keymap_icon_prone"] = R.drawable.pmp_keymap_icon_prone
            PANDA_ICONS["pmp_keymap_icon_recall"] = R.drawable.pmp_keymap_icon_recall
            PANDA_ICONS["pmp_keymap_icon_reload"] = R.drawable.pmp_keymap_icon_reload
            PANDA_ICONS["pmp_keymap_icon_rotate"] = R.drawable.pmp_keymap_icon_rotate
            PANDA_ICONS["pmp_keymap_icon_secondary_weapon"] = R.drawable.pmp_keymap_icon_secondary_weapon
            PANDA_ICONS["pmp_keymap_icon_shoot"] = R.drawable.pmp_keymap_icon_shoot
            PANDA_ICONS["pmp_keymap_icon_shop"] = R.drawable.pmp_keymap_icon_shop
            PANDA_ICONS["pmp_keymap_icon_skill"] = R.drawable.pmp_keymap_icon_skill
            PANDA_ICONS["pmp_keymap_icon_sprint"] = R.drawable.pmp_keymap_icon_sprint
            PANDA_ICONS["pmp_keymap_icon_summon"] = R.drawable.pmp_keymap_icon_summon
            PANDA_ICONS["pmp_keymap_icon_swipe_down"] = R.drawable.pmp_keymap_icon_swipe_down
            PANDA_ICONS["pmp_keymap_icon_swipe_left"] = R.drawable.pmp_keymap_icon_swipe_left
            PANDA_ICONS["pmp_keymap_icon_swipe_right"] = R.drawable.pmp_keymap_icon_swipe_right
            PANDA_ICONS["pmp_keymap_icon_swipe_up"] = R.drawable.pmp_keymap_icon_swipe_up
            PANDA_ICONS["pmp_keymap_icon_switch_player"] = R.drawable.pmp_keymap_icon_switch_player
            PANDA_ICONS["pmp_keymap_icon_tackle"] = R.drawable.pmp_keymap_icon_tackle
            PANDA_ICONS["pmp_keymap_icon_target_lock"] = R.drawable.pmp_keymap_icon_target_lock
            PANDA_ICONS["pmp_keymap_icon_target_switch"] = R.drawable.pmp_keymap_icon_target_switch
            PANDA_ICONS["pmp_keymap_icon_trick"] = R.drawable.pmp_keymap_icon_trick
            PANDA_ICONS["pmp_keymap_icon_turn_left"] = R.drawable.pmp_keymap_icon_turn_left
            PANDA_ICONS["pmp_keymap_icon_turn_right"] = R.drawable.pmp_keymap_icon_turn_right
            PANDA_ICONS["pmp_keymap_icon_ultimate"] = R.drawable.pmp_keymap_icon_ultimate
            PANDA_ICONS["pmp_keymap_icon_weapon"] = R.drawable.pmp_keymap_icon_weapon
            PANDA_ICONS["pmp_keymap_icon_zoom"] = R.drawable.pmp_keymap_icon_zoom
        }

        /**
         * The drawable of a Panda stock keymapper icon, or zero when the name is not one.
         *
         * @param name the icon name the control carries, such as "pmp_keymap_icon_fire".
         */
        fun panda(name: String): Int {
            val id = PANDA_ICONS[name]
            return id ?: 0
        }

        /** The drawable that shows the kind of control {@code type} is. */
        fun of(type: String): Int {
            return when (type) {
                "joystick" -> R.drawable.pmp_joystick_normal
                "analog stick" ->
                // The analog stick: the app's own icon, the same reason the Multiply
                // and the Order have one. It is a control kind the port has and
                // Panda's palette does not, so it has no name to look up.
                R.drawable.ic_joystick
                "aim" -> R.drawable.pmp_sight_normal
                "swipe" -> R.drawable.pmp_swipe_normal
                MapDocument.TYPE_POV -> R.drawable.pmp_mouse_compass
                "shoot" -> R.drawable.pmp_fire_normal
                MapDocument.TYPE_FREE_LOOK ->
                    // The free look: Panda's own icon for it. The type was called "lock" when
                    // the free look was a toggle, and a layout that says "lock" is read as the
                    // free look it is now -- so this is the name the binding carries.
                    R.drawable.pmp_keymap_icon_freelook_default
                "zoom" -> R.drawable.pmp_zoom_normal
                "multiply" ->
                    // The Multiply: the app's own icon, the one the catalogue's tile
                    // carries too. It is not a Panda icon -- a Multiply is not one of the
                    // palette's controls -- so it has no name to look up.
                    R.drawable.ic_multiply
                "order" ->
                    // The Order: the app's own icon as well, for the same reason. An Order
                    // is a kind of control the player binds to a key, and not one of the
                    // palette's controls.
                    R.drawable.ic_order
                "recoil" ->
                    // The recoil: the app's own icon as well, for the same reason. It is a
                    // control the player binds to a key and not one of the palette's.
                    R.drawable.ic_recoil
                "precision" ->
                    // The precise aim: the app's own icon as well, for the same reason.
                    R.drawable.ic_precision
                else ->
                    // A plain key: tap, hold, toggle and rapid are all one button to the eye.
                    R.drawable.pmp_key_normal
            }
        }

        /**
         * The drawable a palette control names, or zero when it names none.
         *
         * <p>The palette carries an icon name per control -- "pmp_keymap_icon_fire",
         * "pmp_keymap_icon_reload" -- and the name is the drawable's own name, so the lookup is a
         * map read over the table above. The names the port used before are still resolved, for a
         * catalogue that was fetched before the switch to Panda's set.
         *
         * <p>**Zero is an answer, not a failure**: a control with no picture is shown by its
         * name, so a name nobody knows must not turn into some other control's picture.
         *
         * @param name the icon name the control carries; empty or unknown gives zero.
         */
        fun byName(name: String): Int {
            val panda = panda(name)
            if (panda != 0) {
                return panda
            }
            return when (name) {
                "pmp_mouse_compass" ->
                    // The POV: Panda's compass art, which is what that app draws for the view.
                    R.drawable.pmp_mouse_compass
                "ic_shoot" -> R.drawable.pmp_fire_normal
                "ic_aim" -> R.drawable.pmp_sight_normal
                "ic_pov" -> R.drawable.pmp_mouse_compass
                "ic_lock" -> R.drawable.pmp_btn_sight_pos_normal
                "ic_zoom" -> R.drawable.pmp_zoom_normal
                "ic_mouse" -> R.drawable.pmp_btn_mouse
                "ic_joystick" -> R.drawable.pmp_joystick_normal
                "ic_wheel" -> R.drawable.ic_wheel
                "ic_jump" -> R.drawable.ic_jump
                "ic_sprint" -> R.drawable.ic_sprint
                "ic_crouch" -> R.drawable.ic_crouch
                "ic_reload" -> R.drawable.ic_reload
                "ic_melee" -> R.drawable.ic_melee
                "ic_use" -> R.drawable.ic_use
                "ic_dash" -> R.drawable.ic_dash
                "ic_skill" -> R.drawable.ic_skill
                else -> 0
            }
        }
    }
}
