package app.grapheneos.esim.rsp

import java.security.MessageDigest

// SGP.22 §5.7.13 confirmation-code transform:
// hashCc = SHA-256( SHA-256(confirmationCode) || transactionId ).

object ConfirmationCode {

    fun hash_cc(confirmation_code: String, transaction_id: ByteArray): ByteArray {
        val md = MessageDigest.getInstance("SHA-256")
        val inner = md.digest(confirmation_code.toByteArray(Charsets.UTF_8))
        md.reset()
        md.update(inner)
        md.update(transaction_id)
        return md.digest()
    }
}
