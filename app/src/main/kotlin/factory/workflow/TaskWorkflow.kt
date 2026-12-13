package factory.workflow

import factory.model.SpecRef
import factory.model.WorkResult
import io.temporal.workflow.SignalMethod
import io.temporal.workflow.WorkflowInterface
import io.temporal.workflow.WorkflowMethod

@WorkflowInterface
interface TaskWorkflow {
    @WorkflowMethod
    fun run(spec: SpecRef): WorkResult

    /** Delivered by a human (or policy bot) for HIGH-tier specs. */
    @SignalMethod
    fun approve(by: String)
}
