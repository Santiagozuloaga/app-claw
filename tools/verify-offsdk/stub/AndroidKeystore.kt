package android.security.keystore

object KeyProperties {
    const val KEY_ALGORITHM_AES = "AES"
    const val BLOCK_MODE_GCM = "GCM"
    const val ENCRYPTION_PADDING_NONE = "NoPadding"
    const val PURPOSE_ENCRYPT = 1
    const val PURPOSE_DECRYPT = 2
}

class KeyGenParameterSpec private constructor(
    val keystoreAlias: String,
    val purposes: Int,
    val blockModes: Array<String>,
    val encryptionPaddings: Array<String>,
    val randomizedEncryptionRequired: Boolean
) : java.security.spec.AlgorithmParameterSpec {
    class Builder(
        private val keystoreAlias: String,
        private val purposes: Int
    ) {
        private var blockModes: Array<String> = emptyArray()
        private var encryptionPaddings: Array<String> = emptyArray()
        private var randomizedEncryptionRequired = true

        fun setBlockModes(vararg values: String) = apply { blockModes = arrayOf(*values) }

        fun setEncryptionPaddings(vararg values: String) = apply { encryptionPaddings = arrayOf(*values) }

        fun setRandomizedEncryptionRequired(value: Boolean) = apply {
            randomizedEncryptionRequired = value
        }

        fun build() = KeyGenParameterSpec(
            keystoreAlias,
            purposes,
            blockModes,
            encryptionPaddings,
            randomizedEncryptionRequired
        )
    }
}
