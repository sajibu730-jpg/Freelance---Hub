package com.freelancehub.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CallLifecycleRulesTest {
    private val caller = "client-1"
    private val recipient = "freelancer-1"
    private val ringing = CallLifecycleRules.Session(
        contractId = "contract-1",
        callerId = caller,
        recipientId = recipient,
        state = CallLifecycleRules.State.RINGING,
        contractActive = true
    )

    @Test fun onlyActiveContractParticipantsCanStartCall() {
        assertTrue(CallLifecycleRules.canStartCall(true, caller, caller, recipient))
        assertTrue(CallLifecycleRules.canStartCall(true, recipient, caller, recipient))
        assertFalse(CallLifecycleRules.canStartCall(false, caller, caller, recipient))
        assertFalse(CallLifecycleRules.canStartCall(true, "outsider", caller, recipient))
        assertFalse(CallLifecycleRules.canStartCall(true, "", caller, recipient))
    }

    @Test fun invalidContractParticipantsCannotStartCall() {
        assertFalse(CallLifecycleRules.canStartCall(true, caller, "", recipient))
        assertFalse(CallLifecycleRules.canStartCall(true, caller, caller, ""))
        assertFalse(CallLifecycleRules.canStartCall(true, caller, caller, caller))
        assertNull(
            CallLifecycleRules.transition(
                ringing.copy(contractId = ""),
                recipient,
                CallLifecycleRules.Action.ACCEPT
            )
        )
        assertNull(
            CallLifecycleRules.transition(
                ringing.copy(callerId = recipient),
                recipient,
                CallLifecycleRules.Action.ACCEPT
            )
        )
    }

    @Test fun onlyInvitedParticipantCanAcceptOrReject() {
        assertEquals(
            CallLifecycleRules.State.ACCEPTED,
            CallLifecycleRules.transition(ringing, recipient, CallLifecycleRules.Action.ACCEPT)
        )
        assertEquals(
            CallLifecycleRules.State.REJECTED,
            CallLifecycleRules.transition(ringing, recipient, CallLifecycleRules.Action.REJECT)
        )
        assertNull(CallLifecycleRules.transition(ringing, caller, CallLifecycleRules.Action.ACCEPT))
        assertNull(CallLifecycleRules.transition(ringing, caller, CallLifecycleRules.Action.REJECT))
    }

    @Test fun callerCanCancelAndEitherParticipantCanEndAcceptedCall() {
        assertEquals(
            CallLifecycleRules.State.CANCELLED,
            CallLifecycleRules.transition(ringing, caller, CallLifecycleRules.Action.CANCEL)
        )
        val accepted = ringing.copy(state = CallLifecycleRules.State.ACCEPTED)
        assertEquals(
            CallLifecycleRules.State.ENDED,
            CallLifecycleRules.transition(accepted, caller, CallLifecycleRules.Action.END)
        )
        assertEquals(
            CallLifecycleRules.State.ENDED,
            CallLifecycleRules.transition(accepted, recipient, CallLifecycleRules.Action.END)
        )
    }

    @Test fun invalidActorsAndTerminalStateTransitionsAreRejected() {
        assertNull(CallLifecycleRules.transition(ringing, "outsider", CallLifecycleRules.Action.CANCEL))
        assertNull(CallLifecycleRules.transition(ringing, recipient, CallLifecycleRules.Action.CANCEL))
        val ended = ringing.copy(state = CallLifecycleRules.State.ENDED)
        assertNull(CallLifecycleRules.transition(ended, caller, CallLifecycleRules.Action.END))
        assertNull(CallLifecycleRules.transition(ended, recipient, CallLifecycleRules.Action.ACCEPT))
    }

    @Test fun inactiveContractCannotBeAccepted() {
        val inactive = ringing.copy(contractActive = false)
        assertNull(CallLifecycleRules.transition(inactive, recipient, CallLifecycleRules.Action.ACCEPT))
    }
}
