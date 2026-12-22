package com.freelancehub.app.data

/**
 * Pure, client-side guard for the in-app call UI.
 *
 * The server remains authoritative: these rules only prevent invalid UI actions
 * and must never replace contract-participant checks in authenticated RPCs.
 */
object CallLifecycleRules {
    enum class State { RINGING, ACCEPTED, REJECTED, MISSED, CANCELLED, ENDED }
    enum class Action { ACCEPT, REJECT, CANCEL, END }

    data class Session(
        val contractId: String,
        val callerId: String,
        val recipientId: String,
        val state: State,
        val contractActive: Boolean
    )

    fun canStartCall(
        contractActive: Boolean,
        currentUserId: String,
        clientId: String,
        freelancerId: String
    ): Boolean {
        if (!contractActive || currentUserId.isBlank() ||
            clientId.isBlank() || freelancerId.isBlank() || clientId == freelancerId
        ) return false
        return currentUserId == clientId || currentUserId == freelancerId
    }

    fun transition(session: Session, actorId: String, action: Action): State? {
        if (session.contractId.isBlank() || session.callerId.isBlank() ||
            session.recipientId.isBlank() || session.callerId == session.recipientId ||
            actorId.isBlank() ||
            (actorId != session.callerId && actorId != session.recipientId)
        ) return null

        return when (action) {
            Action.ACCEPT ->
                if (actorId == session.recipientId && session.state == State.RINGING &&
                    session.contractActive) State.ACCEPTED else null
            Action.REJECT ->
                if (actorId == session.recipientId && session.state == State.RINGING) {
                    State.REJECTED
                } else null
            Action.CANCEL ->
                if (actorId == session.callerId && session.state == State.RINGING) {
                    State.CANCELLED
                } else null
            Action.END ->
                if (session.state == State.ACCEPTED) State.ENDED else null
        }
    }
}
