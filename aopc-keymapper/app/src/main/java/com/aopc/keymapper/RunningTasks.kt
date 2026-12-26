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

import android.app.ActivityManager
import android.app.ActivityTaskManager
import android.os.RemoteException

/**
 * The tasks the framework says are running, and the ones that belong to a game.
 *
 * <p>The task list is a hidden API, and the app already asks for it: the mapper's service
 * needs the game's task id for the frame rate. So the call lives here, once, and the rule
 * that says which task belongs to which game lives here too — the launch path and the
 * service must not disagree about it.
 */
internal object RunningTasks {

    /** How many tasks to ask for. The framework's own default is smaller than a busy desktop. */
    private const val MAX_TASKS = 256

    /**
     * The framework's task list, frontmost first.
     *
     * <p>The order is the framework's: it keeps the task that was brought to the front most
     * recently at the head of the list, and the list is not sorted here.
     *
     * <p>This one throws when the question could not be asked: the caller that has to tell
     * "the game closed" from "the framework would not answer" needs the difference, and
     * [forPackage] is for the callers that do not.
     */
    fun query(): List<ActivityManager.RunningTaskInfo> {
        // INVALID_DISPLAY: every display, not just the one the caller is on.
        return ActivityTaskManager.getService().getTasks(MAX_TASKS, false, false, -1)
    }

    /**
     * The tasks that belong to [pkg], frontmost first -- the order the framework gave them.
     *
     * <p>Empty when the framework refuses the question, and empty when the game is not
     * running: the task list is a convenience here, not a requirement.
     */
    fun forPackage(pkg: String): List<ActivityManager.RunningTaskInfo> {
        val tasks = try {
            query()
        } catch (e: RemoteException) {
            null
        } catch (e: RuntimeException) {
            null
        } catch (e: NoSuchMethodError) {
            null
        }
        if (tasks == null) {
            return emptyList()
        }
        return tasks.filter { task -> belongsTo(pkg, task) }
    }

    /**
     * Whether a task belongs to [pkg].
     *
     * <p>A task belongs to a package when any of its three activities is that package's: the
     * one on top, the one it started from, and the one it was launched with. A permission
     * dialog on top of the game is the game's own task, and the frame rate belongs to the
     * task, not to whatever is drawn over it.
     *
     * <p>The TOP activity alone is not the answer. Another package can sit on top of the
     * game's task -- a runtime-permission dialog is the one that happens on every first
     * run -- and then the top activity is the permission controller's, the game is still
     * running underneath it, and the task is still the game's task. Reading the top
     * activity alone made the mapper call that "the game closed" and take the overlay
     * down with it: measured on the live port on 2026-11-05, Modern Strike asked for a
     * permission, the dialog took the focus, the engine disarmed (correctly -- the game
     * was not the foreground app), and the gone check then read the task list, did not
     * find the game, and closed the mapper while the game was still on the screen.
     */
    fun belongsTo(pkg: String, top: String?, base: String?, original: String?): Boolean {
        return top == pkg || base == pkg || original == pkg
    }

    /**
     * Whether the framework's task belongs to [pkg]. The same rule, over the task itself.
     *
     * <p>A task that is not there is nobody's task: the rule answers false for it, so one
     * missing entry in the framework's list costs that entry and not the whole list.
     */
    fun belongsTo(pkg: String, task: ActivityManager.RunningTaskInfo?): Boolean {
        if (task == null) {
            return false
        }
        return belongsTo(
            pkg,
            task.topActivity?.packageName,
            task.baseActivity?.packageName,
            task.origActivity?.packageName,
        )
    }
}
