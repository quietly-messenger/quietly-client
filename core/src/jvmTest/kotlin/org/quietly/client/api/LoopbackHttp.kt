package org.quietly.client.api

val loopbackHttp = AddressRule { it == "localhost" || it == "127.0.0.1" }
