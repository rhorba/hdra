/**
 * Fan-out: consumes hdra.chat.messages (keyed by conversationId), and the in-process ReceiptAdvanced event (story 2.2)
 * and ConversationChanged (story 7.1), and hands the members to the gateway's LiveDelivery (ADR-4).
 */
package ma.hdra.fanout;
