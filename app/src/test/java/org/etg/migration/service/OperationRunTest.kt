package org.etg.migration.service

import org.etg.migration.model.ExportCategory
import org.etg.migration.model.IssuePhase
import org.etg.migration.model.IssueReason
import org.etg.migration.model.TransferIssue
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OperationRunTest {
    private fun run(outcome: OperationOutcome, failed: Int, vararg reasons: IssueReason) = OperationRun(
        id = 1,
        kind = OperationKind.RESTORE,
        destination = "",
        startedAt = 0,
        outcome = outcome,
        categories = listOf(CategoryOutcome(ExportCategory.SYSTEM_SETTINGS, 5, failed)),
        issues = reasons.map {
            TransferIssue(phase = IssuePhase.IMPORT, category = ExportCategory.SYSTEM_SETTINGS, itemName = "x", reason = it)
        }
    )

    @Test
    fun missingAccessIsOnlyASkip() {
        assertTrue(run(OperationOutcome.PARTIAL, 2, IssueReason.NEEDS_SHIZUKU, IssueReason.NEEDS_WRITE_SETTINGS).onlySkipped)
    }

    @Test
    fun realErrorsStayErrors() {
        assertFalse(run(OperationOutcome.PARTIAL, 2, IssueReason.NEEDS_SHIZUKU, IssueReason.CORRUPTED).onlySkipped)
        assertFalse(run(OperationOutcome.PARTIAL, 3, IssueReason.NEEDS_SHIZUKU).onlySkipped)
        assertFalse(run(OperationOutcome.SUCCESS, 0).onlySkipped)
    }
}
