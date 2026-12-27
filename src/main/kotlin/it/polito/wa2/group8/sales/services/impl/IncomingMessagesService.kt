package it.polito.wa2.group8.sales.services.impl

import it.polito.wa2.group8.sales.domain.messages.interfaces.IncomingMessageI
import it.polito.wa2.group8.sales.repositories.IncomingMessagesRepoI
import it.polito.wa2.group8.sales.services.IncomingMessagesServiceI
import org.springframework.stereotype.Service
import tools.jackson.databind.json.JsonMapper

@Service
class IncomingMessagesService(
    private val incomingMessagesRepo: IncomingMessagesRepoI,
    private val jsonMapper: JsonMapper,
) : IncomingMessagesServiceI {

    override fun insertIfAbsent(message: IncomingMessageI): Boolean {
        val payloadJson = jsonMapper.writeValueAsString(message.payload)

        val linesAffected = incomingMessagesRepo.insertIfAbsent(
            externalMessageId = message.externalMessageId.value,
            messageType = message.messageType.name,
            payload = payloadJson,
            processedAt = message.processedAt,
        )

        return linesAffected == 1
    }
}