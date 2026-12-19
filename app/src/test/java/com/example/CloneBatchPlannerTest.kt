package com.example

import com.example.apkforge.ui.ChainCopyOutcome
import com.example.apkforge.ui.CloneBatchPlanner
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class CloneBatchPlannerTest {

    @Test
    fun planIdentitiesAvoidsInstalledExistingAndIntraBatchCollisions() {
        val installed = setOf("com.example.chat_c1", "com.example.chat_c3")
        val existingClones = setOf("com.example.chat_c2")
        val existingLabels = setOf("Chat 1", "Chat 2", "Chat 4")

        val planned = CloneBatchPlanner.planIdentities(
            basePackageName = "com.example.chat",
            baseAppLabel = "Chat",
            requestedPackageId = null,
            requestedLabel = null,
            copiesCount = 3,
            selfPackageName = "com.apkforge.gad",
            existingPackages = existingClones,
            existingLabels = existingLabels,
            isPackageInstalled = { it in installed }
        )

        assertEquals(3, planned.size)
        val pkgSet = planned.map { it.packageId }.toSet()
        val labelSet = planned.map { it.appLabel }.toSet()
        assertEquals(3, pkgSet.size)
        assertEquals(3, labelSet.size)
        planned.forEach { suggestion ->
            assertTrue("Should skip installed ${suggestion.packageId}", suggestion.packageId !in installed)
            assertTrue("Should skip existing clone ${suggestion.packageId}", suggestion.packageId !in existingClones)
            assertTrue("Should skip existing label ${suggestion.appLabel}", suggestion.appLabel !in existingLabels)
            assertNotEquals("com.apkforge.gad", suggestion.packageId)
        }
        assertEquals(listOf("com.example.chat_c4", "com.example.chat_c5", "com.example.chat_c6"), planned.map { it.packageId })
    }

    @Test
    fun planIdentitiesRespectsFirstOverrideAndClampsCount() {
        val planned = CloneBatchPlanner.planIdentities(
            basePackageName = "com.demo.app",
            baseAppLabel = "Demo",
            requestedPackageId = "com.custom.demo_a",
            requestedLabel = "Demo Alpha",
            copiesCount = 99, // must clamp to MAX_COPIES (5)
            selfPackageName = "com.apkforge.gad",
            existingPackages = emptySet(),
            existingLabels = emptySet(),
            isPackageInstalled = { false }
        )

        assertEquals(CloneBatchPlanner.MAX_COPIES, planned.size)
        assertEquals("com.custom.demo_a", planned.first().packageId)
        assertEquals("Demo Alpha", planned.first().appLabel)
        assertEquals(CloneBatchPlanner.MAX_COPIES, planned.map { it.packageId }.toSet().size)
    }

    @Test
    fun nextInstallableCopySkipsFailedAndInstalledCopies() {
        val tmp1 = File.createTempFile("clone1", ".apk").apply { deleteOnExit() }
        val tmp3 = File.createTempFile("clone3", ".apk").apply { deleteOnExit() }
        val outcomes = listOf(
            ChainCopyOutcome(1, "com.demo.app1", "Demo 1", success = true, outputFile = tmp1, installed = true),
            ChainCopyOutcome(2, "com.demo.app2", "Demo 2", success = false, errorMessage = "Out of space"),
            ChainCopyOutcome(3, "com.demo.app3", "Demo 3", success = true, outputFile = tmp3, installed = false)
        )

        val next = CloneBatchPlanner.nextInstallableCopy(outcomes)
        assertEquals("com.demo.app3", next?.packageId)

        val afterAllInstalled = outcomes.map { if (it.packageId == "com.demo.app3") it.copy(installed = true) else it }
        assertNull(CloneBatchPlanner.nextInstallableCopy(afterAllInstalled))
    }
}
