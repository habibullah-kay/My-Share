
package com.habibitservice.myshare

internal object TransferConfig {

    const val APP_NAME = "My Share"

    const val SERVICE_ID = "com.habibitservice.myshare"

    const val DIRECT_PORT = 8988

    const val SAVE_FOLDER = "My Share"

    const val BUFFER_SIZE = 256 * 1024

    const val RESUME_MESSAGE =
        "আবার সংযোগ করে Send চাপলে যেখানে থেমেছিল সেখান থেকে চলবে"

    const val MESSAGE_FILE_START = 1
    const val MESSAGE_SAVE_ACK = 2
    const val MESSAGE_RESUME_OFFSET = 3

    const val CONNECT_TIMEOUT = 3000
    const val CONNECTION_RETRIES = 30
}
