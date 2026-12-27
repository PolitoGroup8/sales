package it.polito.wa2.group8.sales.services

import it.polito.wa2.group8.sales.domain.messages.interfaces.IncomingMessageI

interface IncomingMessagesServiceI {
    fun insertIfAbsent(message: IncomingMessageI): Boolean
}