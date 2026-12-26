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

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * The guest's cpuinfo, and the three lines of it the Device Manager shows.
 *
 * <p>The file is long -- one block per core -- and the page wants the Hardware
 * line, the number of processors and the Features line.  A file that is not a
 * cpuinfo is not half of one: it is nothing.
 */
class CpuinfoTest {

    /** The port's own guest cpuinfo, as the port ships it. */
    private val portCpuinfo = """
        processor	: 0
        BogoMIPS	: 38.40
        Features	: fp asimd evtstrm aes pmull sha1 sha2 crc32 atomics fphp asimdhp lrcpc dcpop asimddp
        CPU implementer	: 0x51
        CPU architecture: 8

        processor	: 1
        BogoMIPS	: 38.40
        Features	: fp asimd evtstrm aes pmull sha1 sha2 crc32 atomics fphp asimdhp lrcpc dcpop asimddp
        CPU implementer	: 0x51
        CPU architecture: 8

        Hardware	: Qualcomm Technologies, Inc SM8550
    """.trimIndent()

    @Test
    fun theThreeLinesAreReadOutOfTheCpuinfo() {
        val facts = CpuinfoFacts.of(portCpuinfo)
        assertNotNull("the cpuinfo did not parse", facts)
        assertEquals("Qualcomm Technologies, Inc SM8550", facts!!.hardware)
        assertEquals(2, facts.processors)
        assertEquals(
            "fp asimd evtstrm aes pmull sha1 sha2 crc32 atomics fphp asimdhp lrcpc dcpop asimddp",
            facts.features,
        )
    }

    @Test
    fun aFileThatIsNotACpuinfoIsNotOne() {
        // No processor block, no Hardware line: a file like that is not the guest's
        // cpuinfo, and half of it is not half of the truth.
        assertNull(CpuinfoFacts.of(""))
        assertNull(CpuinfoFacts.of("Hardware : Qualcomm Technologies, Inc SM8550"))
        assertNull(CpuinfoFacts.of("processor : 0"))
    }

    @Test
    fun theFeaturesLineIsTheTranslatorsOwnAndNeverMoves() {
        // Two cpuinfos of two SoCs differ in the Hardware line and in nothing else:
        // the Features line is the translator's.
        val other = portCpuinfo.replace("SM8550", "SM8450")
        val one = CpuinfoFacts.of(portCpuinfo)!!
        val two = CpuinfoFacts.of(other)!!
        assertEquals(one.features, two.features)
        assertEquals("Qualcomm Technologies, Inc SM8450", two.hardware)
    }
}
