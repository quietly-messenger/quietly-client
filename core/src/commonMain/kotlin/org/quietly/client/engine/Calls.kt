package org.quietly.client.engine

import org.quietly.client.api.ApiException

/** Whether an exception means "no answer" and not "no". */
internal fun offline(e: Exception): Boolean = e !is ApiException && e !is org.quietly.client.crypto.CryptoException &&
    e !is org.quietly.client.db.DatabaseException && e !is IllegalStateException && e !is IllegalArgumentException
