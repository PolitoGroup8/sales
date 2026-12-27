package it.polito.wa2.group8.sales.messaging.constant

enum class MessageTypes(val wireValue: String) {
    PAYMENT_SUCCESS("PAYMENT_SUCCESS"),
    PAYMENT_FAILED("PAYMENT_FAILED"),
    UNKNOWN("UNKNOWN"),
    ORDER_PAID("ORDER_PAID");

    companion object {
        fun from(value: String?): MessageTypes {
            return entries.firstOrNull { it.wireValue == value } ?: UNKNOWN
        }
    }
}