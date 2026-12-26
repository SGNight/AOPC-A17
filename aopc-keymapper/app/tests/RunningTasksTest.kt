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
import android.content.ComponentName
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Which task belongs to the game.
 *
 * <p>The rule is the one the mapper's service has always used: a task belongs to a package
 * when the package is on top of it, when it is the task's base activity, or when it is the
 * activity the task was launched with. A runtime-permission dialog on top of the game is
 * still the game's own task.
 *
 * <p>The rule is checked twice: once over the three package names, and once over a task
 * built the way the framework builds one -- because the overload over the task is the one
 * the service calls, and it is the one that has to hold the same rule.
 */
class RunningTasksTest {

    @Test
    fun aTaskIsTheGamesWhenItsTopActivityIsTheGame() {
        assertTrue(RunningTasks.belongsTo("com.game", "com.game", "com.other", null))
    }

    @Test
    fun aTaskIsTheGamesWhenTheGameIsUnderneathIt() {
        assertTrue(RunningTasks.belongsTo("com.game", "com.dialog", "com.game", null))
    }

    @Test
    fun aTaskIsTheGamesWhenTheGameIsWhereItStarted() {
        assertTrue(RunningTasks.belongsTo("com.game", null, null, "com.game"))
    }

    @Test
    fun aTaskOfAnotherGameIsNotTheGames() {
        assertFalse(RunningTasks.belongsTo("com.game", "com.other", "com.other", "com.other"))
    }

    @Test
    fun aTaskWithNoActivityAtAllIsNotTheGames() {
        assertFalse(RunningTasks.belongsTo("com.game", null, null, null))
    }

    @Test
    fun theTaskIsTheGamesWhenItsTopActivityIsTheGame() {
        val task = ActivityManager.RunningTaskInfo()
        task.topActivity = ComponentName("com.game", "com.game.Main")
        task.baseActivity = ComponentName("com.other", "com.other.Main")
        assertTrue(RunningTasks.belongsTo("com.game", task))
    }

    @Test
    fun theTaskIsTheGamesWhenTheGameIsUnderneathIt() {
        // The 2026-11-05 bug: the top activity alone is not the answer. A permission
        // dialog on top of the game is the game's own task, and the mapper closed the
        // overlay while the game was still on the screen because the rule read the top
        // activity and did not find the game.
        val task = ActivityManager.RunningTaskInfo()
        task.topActivity = ComponentName("com.dialog", "com.dialog.Permission")
        task.baseActivity = ComponentName("com.game", "com.game.Main")
        task.origActivity = ComponentName("com.game", "com.game.Main")
        assertTrue(RunningTasks.belongsTo("com.game", task))
    }

    @Test
    fun theTaskOfAnotherGameIsNotTheGames() {
        val task = ActivityManager.RunningTaskInfo()
        task.topActivity = ComponentName("com.other", "com.other.Main")
        task.baseActivity = ComponentName("com.other", "com.other.Main")
        task.origActivity = ComponentName("com.other", "com.other.Main")
        assertFalse(RunningTasks.belongsTo("com.game", task))
    }

    @Test
    fun aTaskThatIsNotThereIsNotTheGames() {
        // One missing entry in the framework's list costs that entry, not the whole
        // list: the rule answers false for it and the list carries on.
        assertFalse(RunningTasks.belongsTo("com.game", null))
    }
}
